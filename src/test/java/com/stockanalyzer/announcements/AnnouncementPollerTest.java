package com.stockanalyzer.announcements;

import com.stockanalyzer.announcements.NseAnnouncementFeed.Item;
import com.stockanalyzer.announcements.NseListedCompaniesClient.Listing;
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
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Keeping the listed companies' announcements from NSE's feed, against stand-ins for the feed and NSE's lists. */
class AnnouncementPollerTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final LocalDateTime MORNING = LocalDateTime.of(2026, 12, 2, 10, 0);

    @TempDir
    Path directory;

    private Database database;
    private SqliteAnnouncementRepository repository;
    private final AtomicReference<Instant> now = new AtomicReference<>();
    private List<Item> feed = List.of();
    private List<Listing> lists = List.of(
            listing("ACME", "Acme Widgets Limited"), listing("BOLT", "Bolt Industries Limited"),
            listing("FUT", "Future Things Limited"), listing("FUTDVR", "Future Things Limited"));
    private boolean feedRefuses;
    private boolean listsRefuse;
    private final AtomicInteger listReads = new AtomicInteger();

    @BeforeEach
    void setUp() {
        database = TestDatabase.open(directory);
        repository = new SqliteAnnouncementRepository(database);
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    private AnnouncementPoller poller() {
        return new AnnouncementPoller(() -> {
            if (feedRefuses) {
                throw new MarketDataException("NSE's announcements feed answered HTTP 403", null);
            }
            return feed;
        }, () -> {
            listReads.incrementAndGet();
            if (listsRefuse) {
                throw new MarketDataException("NSE's list of listed companies answered HTTP 503", null);
            }
            return lists;
        }, repository, new AnnouncementMarker(), Clock.fixed(now.get(), IST), Duration.ofHours(12));
    }

    private void at(LocalDateTime time) {
        now.set(time.atZone(IST).toInstant());
    }

    private static Listing listing(String symbol, String name) {
        return new Listing(symbol, name, "EQ", "INE000000000", "main");
    }

    private static Item item(String id, String company, String hint, String category, int hour, String text) {
        return new Item(id, company, hint, category, MORNING.withHour(hour).atZone(IST).toEpochSecond(), text,
                "https://archives.example/" + id + ".pdf");
    }

    @Test
    @DisplayName("a read keeps the listed companies' filings, with their symbols and marks; funds' NAV notices are left out")
    void firstRead() {
        at(MORNING);
        feed = List.of(
                item("a", "ACME WIDGETS  LIMITED", null, "Bagging/Receiving of orders/contracts", 9, "Acme won an order."),
                item("n", "Example ETF", "EXAMPLEBEES", "Declaration of NAV", 9, "The NAV is Rs 12."),
                item("b", "Bolt Industries Limited", null, "Resignation of Director/KMP/SMP", 8, "A director resigned."),
                item("f", "Future Things Limited", null, "Press Release", 7, "A plant was commissioned."));

        AnnouncementPoller.Result result = poller().poll();

        assertEquals(new AnnouncementPoller.Result(4, 3, 3, 0, true), result);
        assertEquals(List.of("a ACME 1", "b BOLT -1", "f FUT 1"), stored(),
                "case and spaces in a name do not count; a name a DVR line shares is the ordinary shares'");
    }

    @Test
    @DisplayName("read again, only what is new is added; NSE's lists are read again only when 12 hours old")
    void laterReads() {
        at(MORNING);
        feed = List.of(item("a", "Acme Widgets Limited", null, "Press Release", 9, null));
        poller().poll();

        at(MORNING.plusMinutes(15));
        feed = List.of(item("a2", "Acme Widgets Limited", null, "Updates", 10, null),
                item("a", "Acme Widgets Limited", null, "Press Release", 9, null));
        assertEquals(new AnnouncementPoller.Result(2, 2, 1, 0, false), poller().poll());
        assertEquals(1, listReads.get());

        at(MORNING.plusHours(12));
        assertTrue(poller().poll().listsRead());
        assertEquals(2, listReads.get());
        assertEquals(List.of("1 1 1", "2 2 1", "2 2 0"), database.read(connection -> {
            List<String> reads = new ArrayList<>();
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery(
                         "SELECT in_feed, kept, added FROM announcement_read WHERE exchange = 'NSE' ORDER BY read_at")) {
                while (rs.next()) {
                    reads.add(rs.getInt(1) + " " + rs.getInt(2) + " " + rs.getInt(3));
                }
            }
            return reads;
        }), "every read is logged");
    }

    @Test
    @DisplayName("a company not on the lists yet is kept without a symbol and gets one when the lists are read again")
    void newListing() {
        at(MORNING);
        feed = List.of(item("c", "Crane Limited", null, "Press Release", 9, "Crane listed today."),
                item("t", "Example Infra Trust", null, "Updates", 9, null));
        assertEquals(new AnnouncementPoller.Result(2, 2, 2, 2, true), poller().poll());

        lists = new ArrayList<>(lists);
        lists.add(new Listing("CRANE", "Crane Limited", "ST", "INE000C01011", "sme"));
        at(MORNING.plusHours(13));
        feed = List.of();
        poller().poll();

        assertEquals(List.of("c CRANE 0", "t null 0"), stored(), "the trust is on neither list and stays without one");
    }

    @Test
    @DisplayName("the symbol NSE starts its line with, when it is listed, decides over the name")
    void symbolHint() {
        at(MORNING);
        feed = List.of(item("h", "Acme Widgets Ltd (formerly Acme Tools)", "ACME", "Updates", 9, null),
                item("x", "Bolt Industries Limited", "NOTLISTED", "Updates", 9, null));
        poller().poll();
        assertEquals(List.of("h ACME 0", "x BOLT 0"), stored());
    }

    @Test
    @DisplayName("a feed that cannot be read fails the run; lists that cannot be read keep those held, unless none are")
    void failures() {
        at(MORNING);
        listsRefuse = true;
        assertThrows(MarketDataException.class, () -> poller().poll(), "no lists held yet: no symbols to give");

        listsRefuse = false;
        poller().poll();
        listsRefuse = true;
        at(MORNING.plusHours(12));
        feed = List.of(item("a", "Acme Widgets Limited", null, "Updates", 9, null));
        assertEquals(new AnnouncementPoller.Result(1, 1, 1, 0, false), poller().poll(), "the lists held still serve");

        feedRefuses = true;
        assertThrows(MarketDataException.class, () -> poller().poll());
    }

    private List<String> stored() {
        return database.read(connection -> {
            List<String> rows = new ArrayList<>();
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery("SELECT id, symbol, marker FROM announcement WHERE exchange = 'NSE' ORDER BY id")) {
                while (rs.next()) {
                    rows.add(rs.getString(1) + " " + rs.getString(2) + " " + rs.getInt(3));
                }
            }
            return rows;
        });
    }
}
