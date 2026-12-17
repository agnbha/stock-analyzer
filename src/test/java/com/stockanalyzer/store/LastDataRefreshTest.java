package com.stockanalyzer.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.stockanalyzer.store.jdbc.SqliteInstrumentRepository;
import com.stockanalyzer.util.JsonMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The "Last data refresh" tile on each dashboard, run over rows with known timestamps: it reports the newest of
 * the sources that page is drawn from, and does not borrow another page's source.
 */
class LastDataRefreshTest {

    private static final Path DASHBOARDS = Path.of("grafana", "dashboards");

    @TempDir
    Path directory;

    private Database database;
    private long instrument;

    @BeforeEach
    void setUp() {
        database = TestDatabase.open(directory);
        instrument = new SqliteInstrumentRepository(database).findOrCreate("WIPRO", "NSE", "CASH");
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    private void execute(String sql, Object... parameters) {
        database.inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                for (int i = 0; i < parameters.length; i++) {
                    statement.setObject(i + 1, parameters[i]);
                }
                statement.executeUpdate();
            }
        });
    }

    private void tradingDay(long ingestedAt) {
        execute("""
                INSERT INTO trading_day (instrument_id, session_date, interval_minutes, candle_count, source, ingested_at)
                VALUES (?, '2026-11-04', 1, 375, 'groww', ?)""", instrument, ingestedAt);
    }

    private void liveCandle(long updatedAt) {
        execute("""
                INSERT INTO live_candle (instrument_id, interval_minutes, ts_epoch, session_date, updated_at)
                VALUES (?, 1, 1793763900, '2026-11-04', ?)""", instrument, updatedAt);
    }

    private long trade(long importedAt) {
        execute("""
                INSERT INTO trade (instrument_id, broker_trade_id, order_id, session_date, executed_ts, side, quantity, price,
                                   product, charges_source, source, imported_at)
                VALUES (?, 't1', 'o1', '2026-11-04', 1793763900, 'BUY', 10, 100, 'MIS', 'MODELLED', 'BROKER', ?)""",
                instrument, importedAt);
        return database.read(connection -> {
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery("SELECT id FROM trade WHERE broker_trade_id = 't1'")) {
                rs.next();
                return rs.getLong(1);
            }
        });
    }

    private void reason(long tradeId, long recordedAt) {
        execute("INSERT INTO trade_reason (trade_id, reason_code, reason_source, recorded_at) VALUES (?, 'X', 'MANUAL', ?)",
                tradeId, recordedAt);
    }

    private void balance(long recordedAt) {
        execute("INSERT INTO account_balance (session_date, cash, source, recorded_at) VALUES ('2026-11-04', 1, 'broker', ?)",
                recordedAt);
    }

    /** The tile is found by its title, or by the name it shows when the title is left empty to save space. */
    private static JsonNode tile(JsonNode root, String name) {
        return StreamSupport.stream(root.path("panels").spliterator(), false)
                .filter(p -> p.path("title").asText().equals(name)
                        || p.path("fieldConfig").path("defaults").path("displayName").asText().equals(name))
                .findFirst().orElse(null);
    }

    private Long refreshedAt(String dashboard) throws IOException {
        JsonNode root = JsonMapper.INSTANCE.readTree(Files.readString(DASHBOARDS.resolve(dashboard)));
        JsonNode tile = tile(root, "Last data refresh");
        assertTrue(tile != null, dashboard + " needs a 'Last data refresh' tile");
        String sql = tile.path("targets").get(0).path("queryText").asText();
        return database.read(connection -> {
            try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
                rs.next();
                long value = rs.getLong(1);
                return rs.wasNull() ? null : value;
            }
        });
    }

    @Test
    @DisplayName("with nothing recorded yet the tiles have nothing to show")
    void empty() throws IOException {
        for (String dashboard : new String[]{"01-overview.json", "03-decision-reasons.json",
                "04-stock-trend.json", "05-watchlist.json", "07-company-details.json", "08-markets.json",
                "09-institutional.json", "10-market-watch.json", "11-liquidity-float.json"}) {
            assertNull(refreshedAt(dashboard), dashboard);
        }
    }

    @Test
    @DisplayName("the account page reports the newest of the fills, the balance and the reasons, and not a candle")
    void overview() throws IOException {
        liveCandle(9_000);
        long trade = trade(1_000);
        balance(2_000);
        reason(trade, 3_000);

        assertEquals(3_000_000L, refreshedAt("01-overview.json"));
    }

    @Test
    @DisplayName("Decision Reasons reports when the reasons were last worked out")
    void reasons() throws IOException {
        long trade = trade(5_000);
        reason(trade, 4_000);

        assertEquals(4_000_000L, refreshedAt("03-decision-reasons.json"));
    }

    private void scan(long runAt) {
        execute("""
                INSERT INTO canslim_run (run_at, screened, evaluated, market_symbol, market_state)
                VALUES (?, 0, 0, 'NIFTYBEES', 'CONFIRMED_UPTREND')""", runAt);
    }

    @Test
    @DisplayName("Watchlist reports when a session was last written to the history")
    void watchlist() throws IOException {
        liveCandle(9_000);
        trade(8_000);
        scan(7_000);
        tradingDay(1_500);

        assertEquals(1_500_000L, refreshedAt("05-watchlist.json"));
    }

    @Test
    @DisplayName("Stock Trend reports the last CAN SLIM scan, which fetches the daily bars its stock is drawn from")
    void stockTrend() throws IOException {
        liveCandle(9_000);
        tradingDay(8_000);
        scan(1_000);
        scan(2_000);

        assertEquals(2_000_000L, refreshedAt("04-stock-trend.json"));
    }

    @Test
    @DisplayName("Bonds and Commodities reports when the series were last read, and nothing of the stocks")
    void markets() throws IOException {
        liveCandle(9_000);
        tradingDay(8_000);
        execute("INSERT INTO market_series (series, observed_on, value, fetched_at) VALUES ('US10Y', '2026-11-16', 5.1, 2500)");
        execute("INSERT INTO market_series (series, observed_on, value, fetched_at) VALUES ('US2Y', '2026-11-16', 4.8, 3000)");

        assertEquals(3_000_000L, refreshedAt("08-markets.json"));
        assertNull(refreshedAt("09-institutional.json"), "the yields are not the institutions' flows");
    }

    @Test
    @DisplayName("Institutional Investment reports when the flows were last read, and Bonds and Commodities does not")
    void institutional() throws IOException {
        execute("INSERT INTO market_series (series, observed_on, value, fetched_at) VALUES ('US10Y', '2026-11-16', 5.1, 9000)");
        execute("INSERT INTO market_series (series, observed_on, value, fetched_at) VALUES ('FPI_EQUITY', '2026-11-18', 10, 4000)");
        execute("INSERT INTO market_series (series, observed_on, value, fetched_at) VALUES ('IDX_FUT_FII_LONG', '2026-11-18', 5, 4500)");

        assertEquals(4_500_000L, refreshedAt("09-institutional.json"));
        assertEquals(9_000_000L, refreshedAt("08-markets.json"), "the flows read later would not move it");
    }

    @Test
    @DisplayName("Market Watch reports when the indices' members were last read, and nothing of the other sources")
    void marketWatch() throws IOException {
        liveCandle(9_000);
        tradingDay(8_000);
        execute("INSERT INTO market_series (series, observed_on, value, fetched_at) VALUES ('US10Y', '2026-11-16', 5.1, 9500)");
        execute("INSERT INTO index_member (index_name, symbol, exchange, index_position, source, fetched_at) "
                + "VALUES ('NIFTY 50', 'WIPRO', 'NSE', 0, 'test', 6000)");
        execute("INSERT INTO index_member (index_name, symbol, exchange, index_position, source, fetched_at) "
                + "VALUES ('SENSEX', 'WIPRO', 'NSE', 1, 'settings', 6500)");

        assertEquals(6_500_000L, refreshedAt("10-market-watch.json"));
    }

    @Test
    @DisplayName("Announcements reports the older of NSE's and BSE's feeds' last reads, and nothing of the other sources")
    void announcements() throws IOException {
        liveCandle(9_000);
        execute("INSERT INTO company_profile (instrument_id, fetched_at) VALUES (?, 8000)", instrument);
        execute("INSERT INTO announcement_read (exchange, read_at, in_feed, kept, added) VALUES ('NSE', 6000, 220, 15, 15)");
        execute("INSERT INTO announcement_read (exchange, read_at, in_feed, kept, added) VALUES ('NSE', 7000, 220, 15, 0)");

        assertEquals(7_000_000L, refreshedAt("12-announcements.json"), "a read with nothing new counts too");

        execute("INSERT INTO announcement_read (exchange, read_at, in_feed, kept, added) VALUES ('BSE', 6500, 900, 40, 40)");
        assertEquals(6_500_000L, refreshedAt("12-announcements.json"), "a feed that has stopped shows");
        execute("INSERT INTO announcement_read (exchange, read_at, in_feed, kept, added) VALUES ('BSE', 7100, 950, 42, 2)");
        assertEquals(7_000_000L, refreshedAt("12-announcements.json"));
    }

    @Test
    @DisplayName("Liquidity and Float reports the newest of the last scan and the last company page read")
    void liquidityAndFloat() throws IOException {
        tradingDay(9_000);
        scan(2_000);
        assertEquals(2_000_000L, refreshedAt("11-liquidity-float.json"), "the scan, which reads the daily bars");
        execute("INSERT INTO company_profile (instrument_id, fetched_at) VALUES (?, 3000)", instrument);
        assertEquals(3_000_000L, refreshedAt("11-liquidity-float.json"), "then the page the shareholding comes from");
    }

    @Test
    @DisplayName("Company Details reports the newest of the last company page read and the latest price")
    void companyDetails() throws IOException {
        tradingDay(1_000);
        liveCandle(2_000);
        assertEquals(2_000_000L, refreshedAt("07-company-details.json"), "the price the ratios are restated at");

        execute("INSERT INTO company_profile (instrument_id, fetched_at) VALUES (?, 5000)", instrument);
        assertEquals(5_000_000L, refreshedAt("07-company-details.json"), "then the page read from screener.in");
    }

    @Test
    @DisplayName("every dashboard has the tile, as a time-since stat like CAN SLIM's Last scan, but Candles and Calls")
    void everyDashboardHasTheTile() throws IOException {
        int checked = 0;
        try (var files = Files.list(DASHBOARDS)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".json")).toList()) {
                JsonNode root = JsonMapper.INSTANCE.readTree(Files.readString(file));
                if (file.getFileName().toString().equals("15-help.json")) {
                    continue; // text only: it reads nothing
                }
                if (file.getFileName().toString().equals("02-candles-and-calls.json")) {
                    assertNull(tile(root, "Last data refresh"),
                            "its header's As of, to the second, says when the price was read");
                    checked++;
                    continue;
                }
                // CAN SLIM and Wedge Pop are each drawn from one scan, and say when it ran; Setups from the two of them.
                String title = java.util.List.of("06-canslim.json", "13-wedge-pop.json", "14-setups.json")
                        .contains(file.getFileName().toString())
                        ? "Last scan" : "Last data refresh";
                JsonNode tile = tile(root, title);
                assertTrue(tile != null, file.getFileName() + " needs a '" + title + "' tile");
                assertEquals("stat", tile.path("type").asText());
                assertEquals("dateTimeFromNow", tile.path("fieldConfig").path("defaults").path("unit").asText(),
                        file.getFileName() + ": shown as how long ago, like Last scan");
                checked++;
            }
        }
        assertEquals(14, checked);
    }

    @Test
    @DisplayName("the tile is a one-line label in the top right corner, so it takes no room from the panels")
    void isASmallLabelInTheTopRightCorner() throws IOException {
        for (String dashboard : new String[]{"01-overview.json", "03-decision-reasons.json",
                "04-stock-trend.json", "05-watchlist.json", "07-company-details.json", "08-markets.json",
                "09-institutional.json", "10-market-watch.json", "11-liquidity-float.json"}) {
            JsonNode root = JsonMapper.INSTANCE.readTree(Files.readString(DASHBOARDS.resolve(dashboard)));
            JsonNode tile = tile(root, "Last data refresh");
            JsonNode at = tile.path("gridPos");
            assertEquals(0, at.path("y").asInt(), dashboard + ": on the first row");
            assertEquals(1, at.path("h").asInt(), dashboard + ": one line high");
            assertEquals(24, at.path("x").asInt() + at.path("w").asInt(), dashboard + ": against the right edge");
            assertTrue(tile.path("transparent").asBoolean(), dashboard + ": no box of its own");

            int left = at.path("x").asInt();
            Set<Integer> bottoms = new TreeSet<>();
            for (JsonNode other : root.path("panels")) {
                if (other == tile) {
                    continue;
                }
                JsonNode o = other.path("gridPos");
                if (o.path("y").asInt() <= 1) {
                    bottoms.add(o.path("y").asInt() + o.path("h").asInt());
                }
                boolean sameRow = o.path("y").asInt() < at.path("y").asInt() + at.path("h").asInt()
                        && o.path("y").asInt() + o.path("h").asInt() > at.path("y").asInt();
                boolean sameColumns = o.path("x").asInt() < 24 && o.path("x").asInt() + o.path("w").asInt() > left;
                assertTrue(!(sameRow && sameColumns), dashboard + ": '" + other.path("title").asText()
                        + "' overlaps the label");
            }
            assertEquals(1, bottoms.size(), dashboard + ": the panels beside and under the label end on one line, "
                    + "so the label does not leave a gap or stagger the tiles; they end at rows " + bottoms);
        }
    }
}
