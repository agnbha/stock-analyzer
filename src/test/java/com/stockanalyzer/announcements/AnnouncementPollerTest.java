package com.stockanalyzer.announcements;

import com.stockanalyzer.markets.MarketDataException;
import com.stockanalyzer.store.Database;
import com.stockanalyzer.store.TestDatabase;
import com.stockanalyzer.store.jdbc.SqliteAnnouncementRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Keeping NSE's announcements up to date, a day's list at a time, against a stand-in for NSE. Made-up companies. */
class AnnouncementPollerTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final LocalDate WEDNESDAY = LocalDate.of(2026, 12, 2);

    @TempDir
    Path directory;

    private Database database;
    private SqliteAnnouncementRepository repository;
    private final AtomicReference<Instant> now = new AtomicReference<>();
    private final List<LocalDate> asked = new ArrayList<>();
    private final List<Long> slept = new ArrayList<>();
    private final Map<LocalDate, List<Announcement>> nse = new HashMap<>();
    private final Set<LocalDate> refused = new HashSet<>();

    @BeforeEach
    void setUp() {
        database = TestDatabase.open(directory);
        repository = new SqliteAnnouncementRepository(database, IST);
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    private AnnouncementPoller poller() {
        Clock clock = new Clock() {
            @Override
            public ZoneId getZone() {
                return IST;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return Clock.fixed(now.get(), zone);
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
        return new AnnouncementPoller(day -> {
            asked.add(day);
            if (refused.contains(day)) {
                throw new MarketDataException("NSE's announcements answered HTTP 403 for " + day, null);
            }
            return nse.getOrDefault(day, List.of());
        }, repository, new AnnouncementMarker(), clock, IST, new AnnouncementPoller.Pace(Duration.ofSeconds(3), 3),
                slept::add);
    }

    private void at(LocalDate day, int hour, int minute) {
        now.set(LocalDateTime.of(day, java.time.LocalTime.of(hour, minute)).atZone(IST).toInstant());
    }

    private static Announcement filing(String seqId, String symbol, LocalDate day, String category, String summary) {
        return new Announcement(seqId, symbol, symbol + " Ltd", "INE000000000", category,
                day.atTime(11, 0).atZone(IST).toEpochSecond(), symbol + " Ltd has informed the Exchange", summary,
                "https://archives.example/" + seqId + ".pdf", "10 KB");
    }

    @Test
    @DisplayName("the first run reads every day of the archive, today first, then back, a pause between")
    void firstRun() {
        nse.put(WEDNESDAY, List.of(filing("1", "ACME", WEDNESDAY, "Bagging/Receiving of orders/contracts", null)));
        nse.put(WEDNESDAY.minusDays(2), List.of(filing("2", "BOLT", WEDNESDAY.minusDays(2), "Resignation", null),
                filing("3", "CRANE", WEDNESDAY.minusDays(2), "Shareholders meeting", null)));
        at(WEDNESDAY, 10, 0);

        AnnouncementPoller.Result result = poller().poll(4);

        assertEquals(List.of(WEDNESDAY, WEDNESDAY.minusDays(1), WEDNESDAY.minusDays(2), WEDNESDAY.minusDays(3)), asked);
        assertEquals(List.of(3000L, 3000L, 3000L), slept);
        assertEquals(new AnnouncementPoller.Result(4, 4, 3, 0, false), result);
        assertEquals(List.of("1 ACME 2026-12-02 1", "2 BOLT 2026-11-30 -1", "3 CRANE 2026-11-30 0"), stored());
    }

    @Test
    @DisplayName("an hour later only today; yesterday again until it is read after 06:00 the day after; gaps made up")
    void laterRuns() {
        at(WEDNESDAY, 10, 0);
        poller().poll(4);
        asked.clear();

        at(WEDNESDAY, 11, 0);
        poller().poll(4);
        assertEquals(List.of(WEDNESDAY), asked, "earlier days were read on Wednesday, after they settled");

        asked.clear();
        at(WEDNESDAY.plusDays(1), 1, 0);
        poller().poll(4);
        assertEquals(List.of(WEDNESDAY.plusDays(1), WEDNESDAY), asked, "Wednesday's late filings may still come");

        asked.clear();
        at(WEDNESDAY.plusDays(3), 9, 0);
        poller().poll(4);
        assertEquals(List.of(WEDNESDAY.plusDays(3), WEDNESDAY.plusDays(2), WEDNESDAY.plusDays(1), WEDNESDAY), asked,
                "the machine slept two days: every day not read since it settled");
    }

    @Test
    @DisplayName("a day NSE refuses is left for the next run; three refusals in a row end the run")
    void refusals() {
        at(WEDNESDAY, 10, 0);
        refused.add(WEDNESDAY.minusDays(1));
        AnnouncementPoller.Result result = poller().poll(3);
        assertEquals(new AnnouncementPoller.Result(3, 2, 0, 1, false), result);

        asked.clear();
        refused.clear();
        at(WEDNESDAY, 11, 0);
        poller().poll(3);
        assertEquals(List.of(WEDNESDAY, WEDNESDAY.minusDays(1)), asked, "the refused day is read on the next run");

        asked.clear();
        refused.addAll(List.of(WEDNESDAY.minusDays(3), WEDNESDAY.minusDays(4), WEDNESDAY.minusDays(5)));
        result = poller().poll(7);
        assertTrue(result.stopped());
        assertEquals(List.of(WEDNESDAY, WEDNESDAY.minusDays(3), WEDNESDAY.minusDays(4), WEDNESDAY.minusDays(5)), asked,
                "the sixth day back is not asked once three in a row were refused");
    }

    @Test
    @DisplayName("read again, a filing keeps the summary NSE gave it before, and takes one NSE has added since")
    void summariesKept() {
        at(WEDNESDAY, 10, 0);
        nse.put(WEDNESDAY, List.of(filing("1", "ACME", WEDNESDAY, "Press Release", "Acme Ltd won an order worth Rs 9 crore.")));
        poller().poll(1);
        nse.put(WEDNESDAY, List.of(filing("1", "ACME", WEDNESDAY, "Press Release", null),
                filing("2", "BOLT", WEDNESDAY, "Press Release", null)));
        at(WEDNESDAY, 11, 0);
        poller().poll(1);
        nse.put(WEDNESDAY, List.of(filing("2", "BOLT", WEDNESDAY, "Press Release", "Bolt Ltd won a contract.")));
        at(WEDNESDAY, 12, 0);
        poller().poll(1);

        assertEquals(List.of("1 Acme Ltd won an order worth Rs 9 crore.", "2 Bolt Ltd won a contract."),
                database.read(connection -> {
                    List<String> rows = new ArrayList<>();
                    try (Statement statement = connection.createStatement();
                         ResultSet rs = statement.executeQuery("SELECT seq_id, summary FROM nse_announcement ORDER BY seq_id")) {
                        while (rs.next()) {
                            rows.add(rs.getString(1) + " " + rs.getString(2));
                        }
                    }
                    return rows;
                }));
    }

    private List<String> stored() {
        return database.read(connection -> {
            List<String> rows = new ArrayList<>();
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery("SELECT seq_id, symbol, day, marker FROM nse_announcement ORDER BY seq_id")) {
                while (rs.next()) {
                    rows.add(rs.getString(1) + " " + rs.getString(2) + " " + rs.getString(3) + " " + rs.getInt(4));
                }
            }
            return rows;
        });
    }
}
