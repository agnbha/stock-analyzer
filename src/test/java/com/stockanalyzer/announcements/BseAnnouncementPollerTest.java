package com.stockanalyzer.announcements;

import com.stockanalyzer.announcements.BseAnnouncementFeed.Item;
import com.stockanalyzer.announcements.NseListedCompaniesClient.Listing;
import com.stockanalyzer.canslim.GrowwInstrumentCatalog.BseEquity;
import com.stockanalyzer.markets.MarketDataException;
import com.stockanalyzer.store.AnnouncementRepository.Marked;
import com.stockanalyzer.store.Database;
import com.stockanalyzer.store.SchemaMigrator;
import com.stockanalyzer.store.TestDatabase;
import com.stockanalyzer.store.jdbc.SqliteAnnouncementRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Keeping the listed companies' announcements from BSE's feed beside NSE's, against stand-ins. Made up. */
class BseAnnouncementPollerTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final LocalDateTime DAY = LocalDateTime.of(2026, 12, 7, 0, 0);

    @TempDir
    Path directory;

    private Database database;
    private SqliteAnnouncementRepository repository;
    private final AtomicReference<Instant> now = new AtomicReference<>();
    private List<Item> feed = List.of();
    private final List<BseEquity> equities = List.of(
            new BseEquity("500001", "ACMEWID", "Acme Widgets", "INE001A01011", "A", "ACME"),
            new BseEquity("500002", "BOLTIND", "Bolt Industries", "INE002B01012", "B", null),
            new BseEquity("500003", "EMBER", "Ember Textiles", "INE003C01013", "X", null),
            new BseEquity("500004", "BOLT", "A Different Bolt", "INE004D01014", "B", null));
    private boolean feedRefuses;
    private boolean equitiesRefuse;
    private final AtomicInteger equityReads = new AtomicInteger();

    @BeforeEach
    void setUp() {
        database = TestDatabase.open(directory);
        repository = new SqliteAnnouncementRepository(database);
        // NSE's lists, as NSE's poller holds them: BOLT's ISIN is known to NSE although not to Groww's list here.
        repository.replaceListings(List.of(new Listing("ACME", "Acme Widgets Limited", "EQ", "INE001A01011", "main"),
                new Listing("BOLT", "Bolt Industries Limited", "EQ", "INE002B01012", "main")), 1);
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    private BseAnnouncementPoller poller() {
        return new BseAnnouncementPoller(() -> {
            if (feedRefuses) {
                throw new MarketDataException("BSE's announcements feed answered HTTP 403", null);
            }
            return feed;
        }, () -> {
            equityReads.incrementAndGet();
            if (equitiesRefuse) {
                throw new MarketDataException("Groww's instrument list not read: HTTP 503", null);
            }
            return equities;
        }, repository, new AnnouncementMarker(), Clock.fixed(now.get(), IST), Duration.ofHours(12));
    }

    private void at(int hour, int minute) {
        now.set(DAY.withHour(hour).withMinute(minute).atZone(IST).toInstant());
    }

    private static long time(int hour, int minute) {
        return DAY.withHour(hour).withMinute(minute).atZone(IST).toEpochSecond();
    }

    private static Item item(String id, String code, String company, int hour, int minute, String headline) {
        return new Item(id, code, company, time(hour, minute), headline, "https://bse.example/" + id + ".pdf");
    }

    /** An NSE filing, as NSE's poller stores it. */
    private void nseFiling(String id, String symbol, int hour, int minute, String category, String text) {
        AnnouncementMarker marker = new AnnouncementMarker();
        repository.save(List.of(new Marked(new Announcement(id, "NSE", symbol, symbol + " Ltd", category,
                time(hour, minute), text, null), marker.mark(category, text))), 1);
    }

    @Test
    @DisplayName("a read keeps the companies' filings under their NSE symbols, or BSE's when NSE does not list them")
    void firstRead() {
        nseFiling("n1", "ACME", 10, 0, "Press Release", "Acme Widgets Limited has informed the Exchange about a release.");
        at(12, 15);
        feed = List.of(
                item("b1", "500001", "Acme Widgets Ltd", 10, 3, "Intimation of submission of media release"),
                item("b2", "500003", "Ember Textiles Ltd", 11, 0, "Ember Textiles receives Letter of Award worth Rs 15 crore"),
                item("b3", "500002", "Bolt Industries Ltd", 12, 0,
                        "The Exchange has received the disclosure under Regulation 29(2) of SEBI (SAST) Regulations, 2011"),
                item("b4", "500004", "A Different Bolt Ltd", 12, 5, "Press Release"),
                item("b5", "544001", "Example Fixed Maturity Plan", 12, 10, "NAV as on 04-12-2026"));

        assertEquals(new BseAnnouncementPoller.Result(5, 3, 3, 1, true), poller().poll());
        assertEquals(List.of(
                "b1 BSE ACME Press Release 0 n1",
                "b2 BSE EMBER Updates 1 -",
                "b3 BSE BOLT Disclosure under SEBI Takeover Regulations 0 -",
                "n1 NSE ACME Press Release 0 -"), stored(),
                "ACME by Groww's NSE twin, BOLT by NSE's own list, EMBER by BSE's symbol; the other BOLT is an NSE "
                        + "company's symbol and the fund is no company: both left out; BSE's copy of ACME's release is "
                        + "paired with NSE's");
        assertEquals(List.of("BSE 5 3 3"), reads());
    }

    @Test
    @DisplayName("read again, only what is new is added; a copy NSE puts out after BSE's read pairs on the next read")
    void laterReads() {
        at(11, 0);
        feed = List.of(item("b1", "500001", "Acme Widgets Ltd", 10, 58, "Press Release"));
        assertEquals(new BseAnnouncementPoller.Result(1, 1, 1, 0, true), poller().poll());

        nseFiling("n1", "ACME", 11, 2, "Press Release", "Acme Widgets Limited has informed the Exchange about a release.");
        at(11, 15);
        feed = List.of(item("b2", "500003", "Ember Textiles Ltd", 11, 10, "Notice of Postal Ballot"),
                item("b1", "500001", "Acme Widgets Ltd", 10, 58, "Press Release"));
        assertEquals(new BseAnnouncementPoller.Result(2, 2, 1, 1, false), poller().poll());
        assertEquals(1, equityReads.get(), "BSE's list is read again only when 12 hours old");
        assertTrue(stored().contains("b1 BSE ACME Press Release 0 n1"), stored().toString());

        at(23, 15);
        feed = List.of();
        assertTrue(poller().poll().listRead());
        assertEquals(List.of("BSE 1 1 1", "BSE 2 2 1", "BSE 0 0 0"), reads());
    }

    @Test
    @DisplayName("BSE's list that cannot be read fails the run until one is held; then the one held serves")
    void failures() {
        at(9, 0);
        equitiesRefuse = true;
        assertThrows(MarketDataException.class, () -> poller().poll(), "no list held yet: no symbols to give");

        equitiesRefuse = false;
        poller().poll();
        equitiesRefuse = true;
        at(21, 30);
        feed = List.of(item("b1", "500003", "Ember Textiles Ltd", 21, 0, "Press Release"));
        BseAnnouncementPoller.Result result = poller().poll();
        assertFalse(result.listRead());
        assertEquals(1, result.kept(), "the list held still serves");

        feedRefuses = true;
        assertThrows(MarketDataException.class, () -> poller().poll());
    }

    @Test
    @DisplayName("v40 keeps what v38 held: NSE's filings and the log of its reads, now NSE's")
    void migration() throws Exception {
        Path file = Files.createTempFile(directory, "v39", ".db");
        Files.deleteIfExists(file);
        try (Database old = Database.open("jdbc:sqlite:" + file, 5000)) {
            new SchemaMigrator(old).migrateTo(39);
            old.inTransaction(connection -> {
                try (Statement s = connection.createStatement()) {
                    s.executeUpdate("INSERT INTO nse_announcement (id, symbol, company, category, announced_at, text, "
                            + "file_url, marker, marker_reason, fetched_at) VALUES ('n1', 'ACME', 'Acme Widgets Limited', "
                            + "'Press Release', 1796000000, 'A release.', NULL, 0, 'no sign either way', 1796000100)");
                    s.executeUpdate("INSERT INTO nse_announcement_read (read_at, in_feed, kept, added, oldest_at, "
                            + "newest_at) VALUES (1796000100, 300, 80, 1, 1795990000, 1796000000)");
                }
            });
            new SchemaMigrator(old).migrate();
            SqliteAnnouncementRepository migrated = new SqliteAnnouncementRepository(old);
            assertEquals(1796000100L, migrated.lastReadAt("NSE"));
            assertEquals(null, migrated.lastReadAt("BSE"));
            assertEquals(List.of("n1 NSE ACME null"), old.read(connection -> {
                List<String> rows = new ArrayList<>();
                try (Statement s = connection.createStatement();
                     ResultSet rs = s.executeQuery("SELECT id, exchange, symbol, same_as FROM announcement")) {
                    while (rs.next()) {
                        rows.add(rs.getString(1) + " " + rs.getString(2) + " " + rs.getString(3) + " " + rs.getString(4));
                    }
                }
                return rows;
            }));
        }
    }

    private List<String> stored() {
        return database.read(connection -> {
            List<String> rows = new ArrayList<>();
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery(
                         "SELECT id, exchange, symbol, category, marker, same_as FROM announcement ORDER BY id")) {
                while (rs.next()) {
                    rows.add(rs.getString(1) + " " + rs.getString(2) + " " + rs.getString(3) + " " + rs.getString(4)
                            + " " + rs.getInt(5) + " " + (rs.getString(6) == null ? "-" : rs.getString(6)));
                }
            }
            return rows;
        });
    }

    private List<String> reads() {
        return database.read(connection -> {
            List<String> rows = new ArrayList<>();
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery(
                         "SELECT exchange, in_feed, kept, added FROM announcement_read ORDER BY read_at")) {
                while (rs.next()) {
                    rows.add(rs.getString(1) + " " + rs.getInt(2) + " " + rs.getInt(3) + " " + rs.getInt(4));
                }
            }
            return rows;
        });
    }
}
