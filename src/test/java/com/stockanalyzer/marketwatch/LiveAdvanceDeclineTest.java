package com.stockanalyzer.marketwatch;

import com.stockanalyzer.canslim.DailyBar;
import com.stockanalyzer.store.Database;
import com.stockanalyzer.store.MarketWatchRepository.LiveBreadth;
import com.stockanalyzer.store.TestDatabase;
import com.stockanalyzer.store.jdbc.SqliteDailyBarRepository;
import com.stockanalyzer.store.jdbc.SqliteInstrumentRepository;
import com.stockanalyzer.store.jdbc.SqliteMarketWatchRepository;
import com.stockanalyzer.util.MarketClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The market's advances and declines during the session, against bars and prices made up for the test. */
class LiveAdvanceDeclineTest {

    private static final MarketClock CLOCK = MarketClock.nse();
    private static final LocalDate MONDAY = LocalDate.of(2026, 11, 30);
    private static final LocalDate TUESDAY = MONDAY.plusDays(1);

    @TempDir
    Path directory;

    private Database database;
    private SqliteMarketWatchRepository repository;
    private final AtomicReference<Instant> now = new AtomicReference<>();
    private final Map<String, Double> prices = new HashMap<>();
    private final List<List<String>> asked = new ArrayList<>();

    @BeforeEach
    void setUp() {
        database = TestDatabase.open(directory);
        repository = new SqliteMarketWatchRepository(database);
        SqliteInstrumentRepository instruments = new SqliteInstrumentRepository(database);
        SqliteDailyBarRepository bars = new SqliteDailyBarRepository(database);
        // Friday's and Monday's closes; OLD has no bar on Monday, the market's previous session for Tuesday.
        store(instruments, bars, "UP", "NSE", 100, 100);
        store(instruments, bars, "DOWN", "NSE", 50, 40);
        store(instruments, bars, "FLAT", "BSE", 20, 25.1);
        store(instruments, bars, "UNPRICED", "BSE", 10, 10);
        long old = instruments.findOrCreate("OLD", "NSE", "CASH");
        bars.upsert(old, List.of(bar(MONDAY.minusDays(3), 70)), bar -> CLOCK.sessionOpenEpoch(bar.date()));
        prices.putAll(Map.of("NSE_UP", 101.0, "NSE_DOWN", 39.95, "BSE_FLAT", 25.1, "NSE_OLD", 99.0));
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    private static void store(SqliteInstrumentRepository instruments, SqliteDailyBarRepository bars, String symbol,
                              String exchange, double friday, double monday) {
        long id = instruments.findOrCreate(symbol, exchange, "CASH");
        bars.upsert(id, List.of(bar(MONDAY.minusDays(3), friday), bar(MONDAY, monday)),
                bar -> CLOCK.sessionOpenEpoch(bar.date()));
    }

    private static DailyBar bar(LocalDate day, double close) {
        return new DailyBar(day, close, close, close, close, 1000);
    }

    private LiveAdvanceDecline counter(int keepSessions) {
        Clock clock = new Clock() {
            @Override
            public java.time.ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
        return new LiveAdvanceDecline(names -> {
            asked.add(names);
            Map<String, Double> priced = new HashMap<>();
            names.forEach(name -> {
                if (prices.containsKey(name)) {
                    priced.put(name, prices.get(name));
                }
            });
            return priced;
        }, day -> day.getDayOfWeek().getValue() < 6, repository, CLOCK, clock, "CASH", 60, keepSessions);
    }

    private void at(LocalDate day, int hour, int minute, int second) {
        now.set(Instant.ofEpochSecond(CLOCK.epochOf(day, LocalTime.of(hour, minute, second))));
    }

    @Test
    @DisplayName("each stock against its close on the previous session; no price, not counted; read under its minute")
    void counts() {
        LiveAdvanceDecline counter = counter(10);
        at(TUESDAY, 10, 15, 42);

        LiveBreadth reading = counter.poll().orElseThrow();

        assertEquals(List.of("BSE_FLAT", "BSE_UNPRICED", "NSE_DOWN", "NSE_UP"), asked.getFirst(),
                "the stocks with a bar on Monday; OLD stopped on Friday");
        assertEquals(new LiveBreadth(TUESDAY, CLOCK.epochOf(TUESDAY, LocalTime.of(10, 15)), 1, 1, 1, 3, 4), reading,
                "UP above 100, DOWN below 40, FLAT at 25.10; UNPRICED has no price");
        assertEquals(List.of("2026-12-01 1 1 1 3 4"), stored());
    }

    @Test
    @DisplayName("nothing is read before the open, after the close or on a holiday")
    void onlyInTheSession() {
        LiveAdvanceDecline counter = counter(10);
        for (Instant instant : List.of(
                Instant.ofEpochSecond(CLOCK.epochOf(TUESDAY, LocalTime.of(9, 14, 59))),
                Instant.ofEpochSecond(CLOCK.epochOf(TUESDAY, LocalTime.of(15, 30, 1))),
                Instant.ofEpochSecond(CLOCK.epochOf(LocalDate.of(2026, 12, 5), LocalTime.of(11, 0))))) {
            now.set(instant);
            assertEquals(Optional.empty(), counter.poll(), instant.toString());
        }
        assertTrue(asked.isEmpty());
        assertTrue(stored().isEmpty());
    }

    @Test
    @DisplayName("a minute read twice keeps the later reading; the previous closes are looked up once a session")
    void sameMinute() {
        LiveAdvanceDecline counter = counter(10);
        at(TUESDAY, 9, 15, 5);
        counter.poll();
        prices.put("NSE_DOWN", 45.0);
        at(TUESDAY, 9, 15, 55);
        counter.poll();

        assertEquals(List.of("2026-12-01 2 0 1 3 4"), stored(), "DOWN went up within the minute");
        assertEquals(2, asked.size());
    }

    @Test
    @DisplayName("only the latest few sessions of readings are kept, dropped when a new session starts")
    void keepsTheLatestSessions() {
        for (LocalDate day : List.of(LocalDate.of(2026, 11, 26), LocalDate.of(2026, 11, 27), MONDAY)) {
            repository.saveLiveBreadth(new LiveBreadth(day, CLOCK.epochOf(day, LocalTime.of(10, 0)), 1, 1, 0, 2, 2), 1);
        }
        at(TUESDAY, 10, 0, 0);

        counter(2).poll();

        assertEquals(List.of("2026-11-30 1 1 0 2 2", "2026-12-01 1 1 1 3 4"), stored());
    }

    @Test
    @DisplayName("a failed reading is logged and the next one tries again; the scheduled task never dies")
    void failuresDoNotStopIt() {
        LiveAdvanceDecline counter = new LiveAdvanceDecline(names -> {
            throw new IllegalStateException("Groww is down");
        }, day -> true, repository, CLOCK, Clock.fixed(Instant.ofEpochSecond(CLOCK.epochOf(TUESDAY,
                LocalTime.of(11, 0))), ZoneOffset.UTC), "CASH", 60, 10);

        counter.runOnce();
        counter.runOnce();

        assertTrue(stored().isEmpty());
    }

    private List<String> stored() {
        return database.read(connection -> {
            List<String> rows = new ArrayList<>();
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery("SELECT session_date, above, below, unchanged, counted, asked "
                         + "FROM live_breadth ORDER BY ts_epoch")) {
                while (rs.next()) {
                    rows.add(rs.getString(1) + " " + rs.getInt(2) + " " + rs.getInt(3) + " " + rs.getInt(4) + " "
                            + rs.getInt(5) + " " + rs.getInt(6));
                }
            }
            return rows;
        });
    }
}
