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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Setups page's queries over a real, migrated database: the stocks in a CAN SLIM or Wedge Pop setup and over (or
 * about to cross) the EMAs chosen, every stock by RS, and the chart's overlays. The stocks and their readings are made up.
 */
class SetupsDashboardTest {

    private static final Path DASHBOARD = Path.of("grafana", "dashboards", "14-setups.json");
    private static final String ALL = "'EMA 10','EMA 20','EMA 50','EMA 200','CAN SLIM bases','Wedge Pop wedges','CAN SLIM pivot','Wedge Pop pivot','Stage 2 pullbacks'";

    @TempDir
    Path directory;

    private Database database;
    private JsonNode root;
    private final Map<String, Long> ids = new LinkedHashMap<>();

    @BeforeEach
    void setUp() throws IOException {
        database = TestDatabase.open(directory);
        root = JsonMapper.INSTANCE.readTree(Files.readString(DASHBOARD));
        for (String symbol : List.of("ALPHA", "BETA", "GAMMA", "DELTA", "EPS", "ZETA")) {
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
        execute("""
                INSERT INTO canslim_run (id, run_at, screened, evaluated, market_state)
                VALUES (1, 1000, 0, 4, 'CONFIRMED_UPTREND')""");
        // ALPHA in CAN SLIM's buy range; BETA a strong chart (RS 80+, C passed, within 5% of the pivot, no signal);
        // GAMMA extended; DELTA nothing.
        score("ALPHA", "BUY_ZONE", 95, 1, 2.0);
        score("BETA", "NONE", 85, 1, -3.0);
        score("GAMMA", "EXTENDED", 70, 1, 9.0);
        score("DELTA", "NONE", 60, 0, -20.0);
        execute("INSERT INTO wedge_pop_run (id, run_at, as_of, scanned) VALUES (1, 1000, '2026-03-06', 5)");
        wedge("ALPHA", "PULLBACK");
        wedge("EPS", "NEAR_PIVOT");
        // The closes against their EMAs: ALPHA over all; BETA 1% under the 10-day, no 200-day; GAMMA 3.8% under the
        // 10-day; EPS and DELTA over all.
        averages("ALPHA", 105, 100.0, 98.0, 90.0, 80.0);
        averages("BETA", 99, 100.0, 95.0, 90.0, null);
        averages("GAMMA", 100, 104.0, 95.0, 90.0, 80.0);
        averages("EPS", 50, 45.0, 45.0, 45.0, 45.0);
        averages("DELTA", 10, 9.0, 9.0, 9.0, 9.0);
        for (Map.Entry<String, Integer> rs : Map.of("ZETA", 99, "ALPHA", 95, "EPS", 90, "BETA", 85, "GAMMA", 70,
                "DELTA", 60).entrySet()) {
            execute("INSERT INTO stock_rs (instrument_id, run_id, as_of, rs_rating, weighted_return) VALUES ("
                    + ids.get(rs.getKey()) + ", 1, '2026-03-06', " + rs.getValue() + ", " + rs.getValue() * 2 + ")");
        }
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    private void execute(String sql) {
        database.inTransaction(connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate(sql);
            }
        });
    }

    private void score(String symbol, String signal, int rs, int cPass, double fromPivot) {
        database.inTransaction(connection -> {
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO canslim_score (run_id, instrument_id, source, as_of, close, letters, letters_passed,
                                               c_pass, rs_rating, pivot, pct_from_pivot, signal, reason)
                    VALUES (1, ?, 'MARKET', '2026-03-06', 100, 'CAN.SLIM', 5, ?, ?, 100, ?, ?, '')""")) {
                insert.setLong(1, ids.get(symbol));
                insert.setInt(2, cPass);
                insert.setInt(3, rs);
                insert.setDouble(4, fromPivot);
                insert.setString(5, signal);
                insert.executeUpdate();
            }
        });
    }

    private void wedge(String symbol, String signal) {
        execute("INSERT INTO wedge_pop_signal (run_id, instrument_id, signal, recent_pop, as_of, close, pivot, reason) "
                + "VALUES (1, " + ids.get(symbol) + ", '" + signal + "', 0, '2026-03-06', 100, 110, '')");
    }

    private void averages(String symbol, double close, Double ema10, Double ema20, Double ema50, Double ema200) {
        execute("INSERT INTO stock_ema (instrument_id, as_of, close, ema10, ema20, ema50, ema200) VALUES ("
                + ids.get(symbol) + ", '2026-03-06', " + close + ", " + ema10 + ", " + ema20 + ", " + ema50 + ", "
                + ema200 + ")");
    }

    private JsonNode panel(int id) {
        for (JsonNode panel : root.path("panels")) {
            if (panel.path("id").asInt() == id) {
                return panel;
            }
        }
        throw new AssertionError("no panel " + id);
    }

    private static String sql(JsonNode query, String overlays, String near) {
        String raw = query.path("rawQueryText").asText(query.path("query").asText());
        if (query.has("queryText")) {
            assertEquals(raw, query.path("queryText").asText());
        }
        String sql = raw.replace("${sector:sqlstring}", "SELECT name FROM sector UNION SELECT 'Unclassified'")
                .replace("${overlays:sqlstring}", overlays).replace("${near}", near).replace("${watched:sqlstring}", "'-'")
                .replace("$frame", "daily").replace("$symbol", "ALPHA").replace("$__from/1000", "0").replace("$__to/1000", "9999999999");
        assertFalse(sql.contains("$"), sql);
        return sql;
    }

    /** Each row as its columns by name. */
    private List<Map<String, Object>> rows(String sql) {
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

    private List<Object> column(List<Map<String, Object>> rows, String name) {
        return rows.stream().map(row -> row.get(name)).toList();
    }

    private List<Map<String, Object>> setups(String overlays, String near) {
        return rows(sql(panel(3).path("targets").get(0), overlays, near));
    }

    @Test
    @DisplayName("the setups: in either scan's setup, over every EMA chosen or under one by no more than the margin, best reading first")
    void setups() {
        List<Map<String, Object>> rows = setups(ALL, "2");

        assertEquals(List.of("ALPHA", "EPS", "BETA"), column(rows, "Symbol"),
                "buy range, near pivot, strong chart; GAMMA is 3.8% under its 10-day EMA; DELTA is in no setup");
        assertEquals("Buy range", rows.get(0).get("CAN SLIM"));
        assertEquals("Pullback in the wedge", rows.get(0).get("Wedge Pop"));
        assertNull(rows.get(1).get("CAN SLIM"));
        assertEquals("Near pivot", rows.get(1).get("Wedge Pop"));
        assertEquals("Strong chart", rows.get(2).get("CAN SLIM"));
        assertEquals(-1.0, ((Number) rows.get(2).get("vs EMA 10 %")).doubleValue(), 1e-9);
        assertNull(rows.get(2).get("vs EMA 200 %"), "too few bars for one, which does not count against it");
        assertEquals(85, ((Number) rows.get(2).get("RS")).intValue());

        assertEquals(List.of("ALPHA", "EPS", "BETA", "GAMMA"), column(setups(ALL, "5"), "Symbol"),
                "within 5%, GAMMA is about to cross");
        assertEquals("Extended", setups(ALL, "5").get(3).get("CAN SLIM"));
        assertEquals(List.of("ALPHA", "EPS", "BETA", "GAMMA"), column(setups("'EMA 50','Wedge Pop wedges'", "2"), "Symbol"),
                "the 10-day EMA not chosen, so not asked of GAMMA");
    }

    @Test
    @DisplayName("the Sector box narrows both tables and the symbols to pick from; All is every stock")
    void sectors() {
        for (String symbol : List.of("ALPHA", "EPS")) {
            execute("INSERT INTO company_profile (instrument_id, fetched_at, sector_code) VALUES (" + ids.get(symbol)
                    + ", 1, 'IN0101')");
        }
        String all = "SELECT name FROM sector UNION SELECT 'Unclassified'";
        String setups = sql(panel(3).path("targets").get(0), ALL, "2");
        String byRs = sql(panel(4).path("targets").get(0), ALL, "2");
        String symbols = null;
        for (JsonNode variable : root.path("templating").path("list")) {
            if (variable.path("name").asText().equals("symbol")) {
                symbols = variable.path("query").asText();
            }
        }
        assertEquals("sector", root.path("templating").path("list").get(0).path("name").asText(), "the first box");

        assertEquals(List.of("ALPHA", "EPS"), column(rows(setups.replace(all, "'Chemicals'")), "Symbol"));
        assertEquals(List.of("ALPHA", "EPS"), column(rows(byRs.replace(all, "'Chemicals'")), "Symbol"));
        assertEquals(List.of("ALPHA", "EPS"), column(rows(symbols.replace("${sector:sqlstring}", "'Chemicals'")), "__value"));
        assertEquals(List.of("BETA"), column(rows(setups.replace(all, "'Unclassified'")), "Symbol"),
                "a company whose page is not read yet");
        assertEquals(List.of("ALPHA", "EPS", "BETA"), column(rows(setups), "Symbol"));
        assertEquals(6, rows(symbols.replace("${sector:sqlstring}", all)).size());
    }

    @Test
    @DisplayName("every stock ranked, strongest RS first; before a scan has stored them, the ones CAN SLIM scored")
    void byRs() {
        String sql = sql(panel(4).path("targets").get(0), ALL, "2");
        List<Map<String, Object>> rows = rows(sql);

        assertEquals(List.of("ZETA", "ALPHA", "EPS", "BETA", "GAMMA", "DELTA"), column(rows, "Symbol"));
        assertNull(rows.get(0).get("Close"), "ZETA was ranked but not read by Wedge Pop");
        assertEquals("Strong chart", rows.get(3).get("CAN SLIM"));

        execute("DELETE FROM stock_rs");
        assertEquals(List.of("ALPHA", "BETA", "GAMMA", "DELTA"), column(rows(sql), "Symbol"));
    }

    @Test
    @DisplayName("MDT: the close over its six-month average, now and one, two and three months back; TI90: the last week's average over the last three months'; blank across a split or without the months")
    void momentum() {
        // ALPHA climbs a rupee a session from 100; BETA halves on its 151st session (a split); GAMMA has 100 sessions.
        closes("ALPHA", 200, i -> 100.0 + i);
        closes("BETA", 200, i -> i < 150 ? 100.0 : 50.0);
        closes("GAMMA", 100, i -> 100.0);
        Map<Object, Map<String, Object>> bySymbol = new LinkedHashMap<>();
        rows(sql(panel(4).path("targets").get(0), ALL, "2")).forEach(row -> bySymbol.put(row.get("Symbol"), row));

        // The six-month average ending on session i of ALPHA is the mean of i-125..i: 100 + i - 62.5.
        Map<String, Object> alpha = bySymbol.get("ALPHA");
        assertEquals(299 / 236.5, (Double) alpha.get("MDT"), 1e-12, "the last close, 299, over the 126 before and it");
        assertEquals(278 / 215.5, (Double) alpha.get("MDT30"), 1e-12, "21 sessions back");
        assertEquals(257 / 194.5, (Double) alpha.get("MDT60"), 1e-12, "42 sessions back");
        assertEquals(236 / 173.5, (Double) alpha.get("MDT90"), 1e-12, "63 sessions back");
        assertEquals(296 / 268.0, (Double) alpha.get("TI90"), 1e-12, "sessions 193-199 average 296, 137-199 average 268");

        Map<String, Object> beta = bySymbol.get("BETA");
        assertNull(beta.get("MDT"), "the split is inside the last six months");
        assertNull(beta.get("MDT30"));
        assertNull(beta.get("MDT60"));
        assertEquals(1.0, (Double) beta.get("MDT90"), 1e-12, "three months back the six months were before the split");
        assertNull(beta.get("TI90"), "the split is inside the last three months");
        closes("DELTA", 200, i -> i < 130 ? 100.0 : 50.0);
        Map<String, Object> delta = rows(sql(panel(4).path("targets").get(0), ALL, "2")).stream()
                .filter(row -> "DELTA".equals(row.get("Symbol"))).findFirst().orElseThrow();
        assertNull(delta.get("MDT"), "its split is inside the six months");
        assertEquals(1.0, (Double) delta.get("TI90"), 1e-12, "but before the three: 137-199 all at 50");

        Map<String, Object> gamma = bySymbol.get("GAMMA");
        assertNull(gamma.get("MDT"), "under six months of closes");
        assertEquals(1.0, (Double) gamma.get("TI90"), 1e-12, "three months are enough for TI90");
        assertNull(bySymbol.get("ZETA").get("MDT"), "no closes at all");
    }

    /** {@code count} daily closes from 2025-06-01, one a day. */
    private void closes(String symbol, int count, java.util.function.IntToDoubleFunction close) {
        database.inTransaction(connection -> {
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO daily_bar (instrument_id, session_date, ts_epoch, open, high, low, close, volume)
                    VALUES (?, ?, 0, ?, ?, ?, ?, 1000)""")) {
                for (int i = 0; i < count; i++) {
                    double c = close.applyAsDouble(i);
                    insert.setLong(1, ids.get(symbol));
                    insert.setString(2, java.time.LocalDate.of(2025, 6, 1).plusDays(i).toString());
                    insert.setDouble(3, c);
                    insert.setDouble(4, c);
                    insert.setDouble(5, c);
                    insert.setDouble(6, c);
                    insert.executeUpdate();
                }
            }
        });
    }

    @Test
    @DisplayName("Setups and the Watchlist offer CAN SLIM's time ranges, 7 days to 2 years, and open on 6 months")
    void timeRanges() throws IOException {
        JsonNode canSlim = JsonMapper.INSTANCE.readTree(Files.readString(Path.of("grafana", "dashboards", "06-canslim.json")));
        JsonNode watchlist = JsonMapper.INSTANCE.readTree(Files.readString(Path.of("grafana", "dashboards", "05-watchlist.json")));
        for (JsonNode page : List.of(root, watchlist)) {
            assertEquals(canSlim.path("timepicker").path("quick_ranges"), page.path("timepicker").path("quick_ranges"),
                    page.path("title").asText());
            assertEquals("now-7d", page.path("timepicker").path("quick_ranges").get(0).path("from").asText());
            assertEquals("now-6M", page.path("time").path("from").asText(), page.path("title").asText());
            assertEquals("now", page.path("time").path("to").asText());
        }
    }

    @Test
    @DisplayName("the chart draws only the overlays chosen, and the hidden pattern drops the rest from its legend")
    void overlays() {
        List<Map<String, Object>> bars = new ArrayList<>();
        database.inTransaction(connection -> {
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO daily_bar (instrument_id, session_date, ts_epoch, open, high, low, close, volume)
                    VALUES (?, date('2026-01-01', '+' || ? || ' days'), ?, 100, 102, 98, ?, 1000)""")) {
                for (int i = 0; i < 30; i++) {
                    insert.setLong(1, ids.get("ALPHA"));
                    insert.setInt(2, i);
                    insert.setLong(3, 1_767_225_600L + i * 86_400L);
                    insert.setDouble(4, 100 + i);
                    insert.executeUpdate();
                }
            }
        });
        bars.addAll(rows(sql(panel(1).path("targets").get(0), "'EMA 10'", "2")));
        assertEquals(30, bars.size());
        assertNull(bars.get(8).get("EMA 10"), "drawn once there are ten bars");
        assertTrue(bars.get(29).get("EMA 10") instanceof Number);
        assertTrue(bars.stream().allMatch(b -> b.get("EMA 20") == null), "not chosen, not drawn");

        JsonNode hidden = null;
        for (JsonNode variable : root.path("templating").path("list")) {
            if (variable.path("name").asText().equals("hidden_series")) {
                hidden = variable;
            }
        }
        assertEquals(2, hidden.path("hide").asInt(), "a variable the page works out, not a box");
        assertEquals("^$", rows(sql(hidden, ALL, "2")).getFirst().values().iterator().next(), "all chosen: none dropped");
        String pattern = (String) rows(sql(hidden, "'EMA 10','Wedge Pop wedges'", "2")).getFirst().values().iterator().next();
        assertEquals("^(EMA 20|EMA 50|EMA 200|CAN SLIM base.*|CAN SLIM pivot.*|Wedge Pop pivot.*|Stage 2 pullback.*)$", pattern);
        assertEquals("$hidden_series", panel(1).path("transformations").get(0).path("options").path("exclude")
                .path("pattern").asText());

        // Every overlay's own series, and only those, are dropped when none is chosen.
        Pattern none = Pattern.compile((String) rows(sql(hidden, "''", "2")).getFirst().values().iterator().next());
        Matcher names = Pattern.compile("AS \"([^\"]+)\"").matcher(panel(1).path("targets").get(0).path("rawQueryText").asText());
        List<String> dropped = new ArrayList<>();
        while (names.find()) {
            if (none.matcher(names.group(1)).matches()) {
                dropped.add(names.group(1));
            }
        }
        assertEquals(List.of("EMA 10", "EMA 20", "EMA 50", "EMA 200", "CAN SLIM base: the pivot", "CAN SLIM base: the low",
                "CAN SLIM base 2: the pivot", "CAN SLIM base 2: the low", "Wedge Pop wedge: the pivot",
                "Wedge Pop wedge: the low", "CAN SLIM pivot", "CAN SLIM pivot point: the high that set it",
                "CAN SLIM pivot: broke out on 1.4× volume or more", "CAN SLIM pivot: cleared on under 1.4× volume",
                "Wedge Pop pivot", "Wedge Pop pivot point: the wedge's highest high", "Wedge Pop pivot: the pop",
                "Stage 2 pullback: the low at an EMA"), dropped);
    }

    @Test
    @DisplayName("a symbol in either table charts it on this page, keeping the overlays, the margin and the time range")
    void symbolsChartHere() {
        for (int id : List.of(3, 4)) {
            JsonNode links = null;
            for (JsonNode override : panel(id).path("fieldConfig").path("overrides")) {
                if (override.path("matcher").path("options").asText().equals("Symbol")) {
                    for (JsonNode property : override.path("properties")) {
                        if (property.path("id").asText().equals("links")) {
                            links = property.path("value");
                        }
                    }
                }
            }
            assertEquals("/d/stockanalyzer-setups/setups?orgId=1&var-symbol=${__value.raw}&${sector:queryparam}&${overlays:queryparam}"
                    + "&${near:queryparam}&${frame:queryparam}&${__url_time_range}", links.get(0).path("url").asText());
        }
    }
}
