package com.stockanalyzer.store;

import com.fasterxml.jackson.databind.JsonNode;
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
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * "vs 52w high %" in the lists of Setups, CAN SLIM, Wedge Pop and the Watchlist: the last close against the highest high
 * of the last 252 sessions, blank across a split. The stocks and their bars are made up.
 */
class YearHighColumnTest {

    private static final Path DASHBOARDS = Path.of("grafana", "dashboards");
    private static final String COLUMN = "vs 52w high %";
    private static final int SESSIONS = 300;

    @TempDir
    Path directory;

    private Database database;
    private final Map<String, Long> ids = new LinkedHashMap<>();

    @BeforeEach
    void setUp() {
        database = TestDatabase.open(directory);
        for (String symbol : List.of("PEAK", "SPLIT", "TOP")) {
            ids.put(symbol, database.inTransaction(connection -> {
                try (Statement statement = connection.createStatement()) {
                    statement.executeUpdate("INSERT INTO instrument (symbol, exchange, segment) VALUES ('" + symbol
                            + "', 'NSE', 'CASH')");
                    try (ResultSet rs = statement.executeQuery("SELECT last_insert_rowid()")) {
                        rs.next();
                        return rs.getLong(1);
                    }
                }
            }));
        }
        // PEAK closes at 150 throughout; its highest high of the last 252 sessions is 200 (session 100), and an older
        // 500 (session 10) is more than a year back. SPLIT halves on session 280. TOP climbs to a high on its last bar.
        bars("PEAK", i -> 150.0, i -> i == 10 ? 500.0 : i == 100 ? 200.0 : 150.0);
        bars("SPLIT", i -> i < 280 ? 100.0 : 50.0, i -> i < 280 ? 101.0 : 51.0);
        bars("TOP", i -> 100.0 + i, i -> 100.0 + i);

        execute("INSERT INTO canslim_run (id, run_at, screened, evaluated, market_state) VALUES (1, 1000, 0, 3, 'CONFIRMED_UPTREND')");
        execute("INSERT INTO wedge_pop_run (id, run_at, as_of, scanned) VALUES (1, 1000, '2025-10-27', 3)");
        for (String symbol : ids.keySet()) {
            long id = ids.get(symbol);
            execute("INSERT INTO canslim_score (run_id, instrument_id, source, as_of, close, letters, letters_passed, c_pass,"
                    + " rs_rating, pivot, pct_from_pivot, signal, reason) VALUES (1, " + id
                    + ", 'MARKET', '2025-10-27', 100, 'CAN.SLIM', 5, 1, 85, 100, 0, 'BUY_ZONE', '')");
            execute("INSERT INTO wedge_pop_signal (run_id, instrument_id, signal, recent_pop, as_of, close, pivot, reason)"
                    + " VALUES (1, " + id + ", 'PULLBACK', 1, '2025-10-27', 100, 100, '')");
            execute("INSERT INTO stock_ema (instrument_id, as_of, close, ema10, ema20, ema50, ema200) VALUES (" + id
                    + ", '2025-10-27', 100, 90, 90, 90, 90)");
            execute("INSERT INTO stock_rs (instrument_id, run_id, as_of, rs_rating, weighted_return) VALUES (" + id
                    + ", 1, '2025-10-27', 85, 10)");
        }
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    @Test
    @DisplayName("every list on Setups, CAN SLIM, Wedge Pop and the Watchlist: the close against the year's high, blank across a split")
    void everyList() throws IOException {
        Map<String, Object> expected = new TreeMap<>();
        expected.put("PEAK", -25.0);
        expected.put("SPLIT", null);
        expected.put("TOP", 0.0);

        Map<String, List<Integer>> lists = Map.of(
                "14-setups.json", List.of(3, 4),
                "06-canslim.json", List.of(10, 11, 12, 30),
                "13-wedge-pop.json", List.of(10, 11, 12),
                "05-watchlist.json", List.of(3));
        for (Map.Entry<String, List<Integer>> page : lists.entrySet()) {
            for (int id : page.getValue()) {
                String where = page.getKey() + " panel " + id;
                // Each list's own reading: the buys, the strong charts, the sells.
                if (page.getKey().equals("06-canslim.json")) {
                    execute("UPDATE canslim_score SET signal = '" + switch (id) {
                        case 11 -> "SELL_STOP_LOSS";
                        case 12 -> "NONE";
                        default -> "BUY_ZONE";
                    } + "'");
                }
                if (page.getKey().equals("13-wedge-pop.json")) {
                    execute("UPDATE wedge_pop_signal SET signal = '" + (id == 11 ? "SELL_FAILED" : "PULLBACK") + "'");
                }
                JsonNode panel = panel(page.getKey(), id);
                Map<String, Object> found = new TreeMap<>();
                for (Map<String, Object> row : select(sql(panel))) {
                    assertTrue(row.containsKey(COLUMN), where);
                    found.put((String) row.get("Symbol"), row.get(COLUMN));
                }
                assertEquals(expected, found, where);
                assertColored(panel, where);
            }
        }
    }

    @Test
    @DisplayName("CAN SLIM's score sheet shows the same column in place of its own distance below the high")
    void canSlimScoreSheet() throws IOException {
        JsonNode panel = panel("06-canslim.json", 30);
        String query = panel.path("targets").get(0).path("rawQueryText").asText();
        assertFalse(query.contains("Below 52w high"), "the old column is gone");
        for (JsonNode override : panel.path("fieldConfig").path("overrides")) {
            assertFalse(override.path("matcher").path("options").asText().startsWith("Below 52w"));
        }
    }

    @Test
    @DisplayName("on the Watchlist's held stocks, the live price: over the year's high it is a new high, 0%")
    void heldAtTheLivePrice() throws IOException {
        execute("INSERT INTO account_balance (profile, session_date, cash, source, recorded_at)"
                + " VALUES ('first', '2025-10-27', 1000, 'broker', 0)");
        execute("INSERT INTO account_holding (profile, session_date, symbol, quantity, average_price, market_value, recorded_at)"
                + " VALUES ('first', '2025-10-27', 'PEAK', 10, 100, 1000, 0), ('first', '2025-10-27', 'TOP', 5, 100, 500, 0),"
                + " ('first', '2025-10-27', 'SPLIT', 5, 100, 500, 0)");
        // PEAK trades at 160 the next morning, TOP at 450, over its high of 399.
        String last = LocalDate.of(2025, 1, 1).plusDays(SESSIONS - 1).toString();
        String next = LocalDate.parse(last).plusDays(1).toString();
        execute("INSERT INTO live_price (exchange, symbol, session_date, ts_epoch, price, previous_close) VALUES"
                + " ('NSE', 'PEAK', '" + next + "', 0, 160, 150), ('NSE', 'TOP', '" + next + "', 0, 450, 399)");
        JsonNode panel = panel("05-watchlist.json", 6);
        Map<String, Object> found = new TreeMap<>();
        for (Map<String, Object> row : select(sql(panel))) {
            found.put((String) row.get("Symbol"), row.get(COLUMN));
        }
        Map<String, Object> expected = new TreeMap<>();
        expected.put("PEAK", -20.0);
        expected.put("SPLIT", null);
        expected.put("TOP", 0.0);
        assertEquals(expected, found);
        assertColored(panel, "held");
    }

    /** Green within 15% of the high, yellow within 25%, red further. */
    private static void assertColored(JsonNode panel, String where) {
        JsonNode steps = null;
        for (JsonNode override : panel.path("fieldConfig").path("overrides")) {
            if (override.path("matcher").path("options").asText().equals(COLUMN)) {
                for (JsonNode property : override.path("properties")) {
                    if (property.path("id").asText().equals("thresholds")) {
                        steps = property.path("value").path("steps");
                    }
                }
            }
        }
        assertEquals("[{\"color\":\"red\",\"value\":null},{\"color\":\"yellow\",\"value\":-25},{\"color\":\"green\",\"value\":-15}]",
                String.valueOf(steps), where);
    }

    private void bars(String symbol, java.util.function.IntToDoubleFunction close, java.util.function.IntToDoubleFunction high) {
        database.inTransaction(connection -> {
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO daily_bar (instrument_id, session_date, ts_epoch, open, high, low, close, volume)
                    VALUES (?, ?, 0, ?, ?, ?, ?, 1000)""")) {
                for (int i = 0; i < SESSIONS; i++) {
                    insert.setLong(1, ids.get(symbol));
                    insert.setString(2, LocalDate.of(2025, 1, 1).plusDays(i).toString());
                    insert.setDouble(3, close.applyAsDouble(i));
                    insert.setDouble(4, high.applyAsDouble(i));
                    insert.setDouble(5, close.applyAsDouble(i) - 1);
                    insert.setDouble(6, close.applyAsDouble(i));
                    insert.executeUpdate();
                }
            }
        });
    }

    private void execute(String sql) {
        database.inTransaction(connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate(sql);
            }
        });
    }

    private static JsonNode panel(String page, int id) throws IOException {
        for (JsonNode panel : JsonMapper.INSTANCE.readTree(Files.readString(DASHBOARDS.resolve(page))).path("panels")) {
            if (panel.path("id").asInt() == id) {
                return panel;
            }
        }
        throw new AssertionError("no panel " + id + " on " + page);
    }

    private static String sql(JsonNode panel) {
        JsonNode query = panel.path("targets").get(0);
        String raw = query.path("rawQueryText").asText();
        assertEquals(raw, query.path("queryText").asText());
        String sql = raw.replace("${watched:sqlstring}", "'PEAK','SPLIT','TOP'")
                .replace("${sector:sqlstring}", "SELECT sector FROM v_instrument_sector")
                .replace("${overlays:sqlstring}", "'EMA 10'").replace("${near}", "2");
        assertFalse(sql.contains("$"), sql);
        return sql;
    }

    private List<Map<String, Object>> select(String sql) {
        return database.read(connection -> {
            List<Map<String, Object>> rows = new ArrayList<>();
            try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
                ResultSetMetaData meta = rs.getMetaData();
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int i = 1; i <= meta.getColumnCount(); i++) {
                        row.put(meta.getColumnLabel(i), rs.getObject(i));
                    }
                    rows.add(row);
                }
            }
            return rows;
        });
    }
}
