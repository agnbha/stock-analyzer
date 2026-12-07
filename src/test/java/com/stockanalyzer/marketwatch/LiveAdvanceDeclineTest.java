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
        assertEquals(new LiveBreadth(TUESDAY, CLOCK.epochOf(TUESDAY, LocalTime.of(10, 15)), 1, 1, 1, 3, 4, 0, 0, 0, 0),
                reading,
                "UP above 100, DOWN below 40, FLAT at 25.10; UNPRICED has no price");
        assertEquals(List.of("2026-12-01 1 1 1 3 4"), stored());
    }

    @Test
    @DisplayName("the stocks 2% and 5% or more up and down, a move of exactly that much among them; each stock's price kept")
    void moves() {
        SqliteInstrumentRepository instruments = new SqliteInstrumentRepository(database);
        SqliteDailyBarRepository bars = new SqliteDailyBarRepository(database);
        store(instruments, bars, "LEAP", "NSE", 190, 200);
        store(instruments, bars, "NEARLY", "NSE", 100, 100);
        store(instruments, bars, "SLIP", "BSE", 52, 50);
        store(instruments, bars, "DIVE", "NSE", 80, 80);
        prices.putAll(Map.of("NSE_LEAP", 210.0, "NSE_NEARLY", 101.99, "BSE_SLIP", 49.0, "NSE_DIVE", 75.0));
        LiveAdvanceDecline counter = counter(10);
        at(TUESDAY, 10, 15, 42);

        LiveBreadth reading = counter.poll().orElseThrow();

        assertEquals(List.of(3, 3, 1, 7, 8), List.of(reading.above(), reading.below(), reading.unchanged(),
                reading.counted(), reading.asked()), "UP, LEAP, NEARLY above; DOWN, SLIP, DIVE below; FLAT at its close");
        assertEquals(List.of(1, 2, 1, 1), List.of(reading.upBy2(), reading.downBy2(), reading.upBy5(), reading.downBy5()),
                "LEAP exactly 5% up counts for 2% and 5%; NEARLY's 1.99% for neither; SLIP exactly 2% down; DIVE 6.25% down");
        assertEquals(List.of("2026-12-01 3 3 1 7 8 1 2 1 1"), stored());
        assertEquals(List.of("BSE FLAT 25.1 25.1", "BSE SLIP 49.0 50.0", "NSE DIVE 75.0 80.0", "NSE DOWN 39.95 40.0",
                        "NSE LEAP 210.0 200.0", "NSE NEARLY 101.99 100.0", "NSE UP 101.0 100.0"),
                livePrices("2026-12-01"), "every stock priced, beside its close on Monday; UNPRICED has none");

        prices.remove("NSE_DIVE");
        prices.put("NSE_UP", 103.0);
        at(TUESDAY, 10, 16, 2);
        counter.poll();
        assertTrue(livePrices("2026-12-01").contains("NSE UP 103.0 100.0"), "the later price replaces the earlier");
        assertTrue(livePrices("2026-12-01").contains("NSE DIVE 75.0 80.0"), "a stock not priced keeps its last price");

        at(TUESDAY.plusDays(1), 9, 15, 2);
        counter.poll();
        assertEquals(List.of(), livePrices("2026-12-01"), "the next session's first reading drops the last one's prices");
        assertEquals(6, livePrices("2026-12-02").size());
    }

    private List<String> livePrices(String session) {
        return database.read(connection -> {
            List<String> rows = new ArrayList<>();
            try (java.sql.PreparedStatement select = connection.prepareStatement("SELECT exchange, symbol, price, "
                    + "previous_close FROM live_price WHERE session_date = ? ORDER BY exchange, symbol")) {
                select.setString(1, session);
                try (ResultSet rs = select.executeQuery()) {
                    while (rs.next()) {
                        rows.add(rs.getString(1) + " " + rs.getString(2) + " " + rs.getDouble(3) + " " + rs.getDouble(4));
                    }
                }
            }
            return rows;
        });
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

        assertEquals(List.of("2026-12-01 2 0 1 3 4 1 0 1 0"), stored(), "DOWN went up within the minute, 12.5% over its close");
        assertEquals(2, asked.size());
    }

    @Test
    @DisplayName("only the latest few sessions of readings are kept, dropped when a new session starts")
    void keepsTheLatestSessions() {
        for (LocalDate day : List.of(LocalDate.of(2026, 11, 26), LocalDate.of(2026, 11, 27), MONDAY)) {
            repository.saveLiveBreadth(new LiveBreadth(day, CLOCK.epochOf(day, LocalTime.of(10, 0)), 1, 1, 0, 2, 2, 0, 0,
                    0, 0), 1);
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

    @Test
    @DisplayName("each reading starts two seconds into a minute, whenever the one before it ended")
    void onTheMinute() {
        LiveAdvanceDecline counter = counter(10);
        long minute = CLOCK.epochOf(TUESDAY, LocalTime.of(10, 16)) * 1000;

        assertEquals(19_500, counter.millisToNextReading(minute - 60_000 + 42_500), "10:15:42.5 waits for 10:16:02");
        assertEquals(1_000, counter.millisToNextReading(minute + 1_000), "10:16:01 still has 10:16's reading to come");
        assertEquals(60_000, counter.millisToNextReading(minute + 2_000), "taken at 10:16:02, the next is 10:17:02");
        assertEquals(48_000, counter.millisToNextReading(minute + 14_000), "a 12-second reading, then 10:17:02");
        assertEquals(10_000, counter.millisToNextReading(minute + 52_000), "one that ran 50 s still makes 10:17");
        assertEquals(50_000, counter.millisToNextReading(minute + 72_000),
                "one that ran past 10:17:02 leaves 10:17 out, rather than reading twice in a row");
    }

    @Test
    @DisplayName("a longer interval reads at its whole multiples: two minutes is every even minute")
    void longerInterval() {
        LiveAdvanceDecline counter = new LiveAdvanceDecline(names -> Map.of(), day -> true, repository, CLOCK,
                Clock.systemUTC(), "CASH", 120, 10);
        long even = CLOCK.epochOf(TUESDAY, LocalTime.of(10, 16)) * 1000;

        assertEquals(122_000 - 30_000, counter.millisToNextReading(even + 30_000), "10:16:30 waits for 10:18:02");
    }

    @Test
    @DisplayName("a timer that fires a little early still stores the reading under the minute it was meant for")
    void earlyTimer() {
        LiveAdvanceDecline counter = counter(10);
        now.set(Instant.ofEpochSecond(CLOCK.epochOf(TUESDAY, LocalTime.of(10, 16, 1))).plusMillis(990));

        assertEquals(CLOCK.epochOf(TUESDAY, LocalTime.of(10, 16)), counter.poll().orElseThrow().tsEpoch());
    }

    private List<String> stored() {
        return database.read(connection -> {
            List<String> rows = new ArrayList<>();
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery("SELECT session_date, above, below, unchanged, counted, asked, "
                         + "up_2pct, down_2pct, up_5pct, down_5pct FROM live_breadth ORDER BY ts_epoch")) {
                while (rs.next()) {
                    String moves = rs.getInt(7) + rs.getInt(8) + rs.getInt(9) + rs.getInt(10) == 0 ? ""
                            : " " + rs.getInt(7) + " " + rs.getInt(8) + " " + rs.getInt(9) + " " + rs.getInt(10);
                    rows.add(rs.getString(1) + " " + rs.getInt(2) + " " + rs.getInt(3) + " " + rs.getInt(4) + " "
                            + rs.getInt(5) + " " + rs.getInt(6) + moves);
                }
            }
            return rows;
        });
    }
}
