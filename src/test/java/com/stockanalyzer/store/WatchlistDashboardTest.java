package com.stockanalyzer.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.stockanalyzer.canslim.DailyBar;
import com.stockanalyzer.store.jdbc.SqliteDailyBarRepository;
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
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Watchlist: a Watch column on the lists of Setups, CAN SLIM and Wedge Pop that adds a stock or takes it off, written
 * by Grafana to a file of its own (grafana/watchlist.sql), and the Watchlist page that shows them with the chart of
 * Setups, which also marks each scan's pivot.
 */
class WatchlistDashboardTest {

    private static final Path DASHBOARDS = Path.of("grafana", "dashboards");
    private static final String WATCHLIST = "stock-analyzer-watchlist";
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    /** Each page with a Watch column: its tables, and the page a click on one reloads. */
    private static final Map<String, List<Integer>> TABLES = new TreeMap<>(Map.of(
            "05-watchlist.json", List.of(6, 3),
            "06-canslim.json", List.of(10, 11, 12, 30),
            "13-wedge-pop.json", List.of(10, 11, 12),
            "14-setups.json", List.of(3, 4)));
    private static final Map<String, String> PAGE = Map.of(
            "05-watchlist.json", "/d/stockanalyzer-watchlist/watchlist?",
            "06-canslim.json", "/d/stockanalyzer-canslim/can-slim?",
            "13-wedge-pop.json", "/d/stockanalyzer-wedgepop/wedge-pop?",
            "14-setups.json", "/d/stockanalyzer-setups/setups?");

    @TempDir
    Path directory;

    private Database database;
    private Connection watchlist;

    @BeforeEach
    void setUp() throws Exception {
        database = TestDatabase.open(directory);
        watchlist = DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("watchlist.db"));
        try (Statement statement = watchlist.createStatement()) {
            String script = Files.readString(Path.of("grafana", "watchlist.sql")).replaceAll("--[^\n]*", "");
            for (String sql : script.split(";")) {
                String stripped = sql.strip();
                if (!stripped.isEmpty()) {
                    statement.execute(stripped);
                }
            }
        }
    }

    @AfterEach
    void tearDown() throws SQLException {
        watchlist.close();
        database.close();
    }

    // ---- writing the watchlist

    @Test
    @DisplayName("a click adds or drops; a newer stamp wins, the same stamp may turn it back, an older one changes nothing")
    void changes() throws Exception {
        assertEquals("ACME:1", apply("add:ACME:100"));
        assertEquals(List.of("-", "ACME"), watched());

        assertNull(apply("add:ACME:100"), "the same link again, as on a reload: nothing to do");
        assertEquals("ACME:0", apply("drop:ACME:100"), "unticked before the page reloaded its time: same stamp");
        assertEquals(List.of("-"), watched(), "the '-' keeps the list from being empty");
        assertNull(apply("add:ACME:90"), "an older link, brought back by the Back button: changes nothing");
        assertNull(apply("drop:ACME:100"));
        assertEquals("ACME:1", apply("add:ACME:250"));
        assertEquals("BOLT:1", apply("add:BOLT:250"));
        assertEquals(List.of("-", "ACME", "BOLT"), watched().stream().sorted().toList());
    }

    @Test
    @DisplayName("the day a stock went on is the latest time it was added, kept while it stays on")
    void addedOn() throws Exception {
        apply("add:ACME:100");
        execute("UPDATE watchlist SET added_at = 1000, changed_at = 1000");
        apply("add:ACME:200");
        assertEquals(1000L, single("SELECT added_at FROM watchlist"), "already on: the day it went on stays");
        apply("drop:ACME:300");
        assertEquals(1000L, single("SELECT added_at FROM watchlist"));
        apply("add:ACME:400");
        assertTrue(single("SELECT added_at FROM watchlist") > 1000L, "put on again: today");
    }

    @Test
    @DisplayName("nothing, or anything else in the box, writes nothing; a quote in it is only text")
    void nothingElse() throws Exception {
        for (String value : List.of("", "add", "add:", "add:ACME", "add::5", "keep:ACME:5", "add:ACME:0",
                "add:ACME:x", "add:A');DROP TABLE watchlist;--:5")) {
            String result = apply(value);
            assertTrue(result == null || result.startsWith("A');DROP"), value + ": " + result);
        }
        assertEquals(1L, single("SELECT COUNT(*) FROM watchlist"), "only the odd symbol, as a symbol");
        assertEquals(1L, single("SELECT COUNT(*) FROM sqlite_master WHERE name = 'watchlist'"));
    }

    /** The apply variable's query, with the change box as Grafana writes it ('...', quotes doubled). */
    private String apply(String change) throws Exception {
        String sql = variable("14-setups.json", "apply").path("query").asText()
                .replace("${change:sqlstring}", "'" + change.replace("'", "''") + "'");
        try (Statement statement = watchlist.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private List<String> watched() throws Exception {
        String sql = variable("14-setups.json", "watched").path("query").asText().replace("$apply", "x");
        List<String> values = new ArrayList<>();
        try (Statement statement = watchlist.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
            while (rs.next()) {
                values.add(rs.getString(1));
            }
        }
        return values;
    }

    private void execute(String sql) throws SQLException {
        try (Statement statement = watchlist.createStatement()) {
            statement.execute(sql);
        }
    }

    private long single(String sql) throws SQLException {
        try (Statement statement = watchlist.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    // ---- the variables and the Watch column

    @Test
    @DisplayName("each page reads and writes the watchlist through its own datasource, before its panels")
    void variables() throws IOException {
        for (String page : TABLES.keySet()) {
            JsonNode change = variable(page, "change");
            assertEquals("textbox", change.path("type").asText(), page);
            assertEquals(2, change.path("hide").asInt(), page);
            assertFalse(change.path("skipUrlSync").asBoolean(), page + ": the link sets it in the address");

            JsonNode apply = variable(page, "apply");
            assertEquals(WATCHLIST, apply.path("datasource").path("uid").asText(), page);
            assertEquals(1, apply.path("refresh").asInt(), page + ": when the page loads, or the change does");
            assertTrue(apply.path("skipUrlSync").asBoolean(), page);
            assertTrue(apply.path("query").asText().contains("${change:sqlstring}"), page);

            JsonNode watched = variable(page, "watched");
            assertEquals(WATCHLIST, watched.path("datasource").path("uid").asText(), page);
            assertTrue(watched.path("query").asText().contains("$apply"), page + ": read after the write");
            assertTrue(watched.path("includeAll").asBoolean() && watched.path("multi").asBoolean(), page);
            assertEquals("$__all", watched.path("current").path("value").get(0).asText(),
                    page + ": every stock on it, whatever the list holds after a change");
            assertTrue(watched.path("skipUrlSync").asBoolean(), page);
            assertEquals(apply.path("query"), variable("14-setups.json", "apply").path("query"), page);
        }
    }

    @Test
    @DisplayName("every list of stocks has a Watch column first: ⬜ adds, ✅ takes off, and the click stays on the page")
    void watchColumns() throws IOException {
        int checked = 0;
        for (Map.Entry<String, List<Integer>> page : TABLES.entrySet()) {
            for (int id : page.getValue()) {
                JsonNode panel = panel(page.getKey(), id);
                String where = page.getKey() + " panel " + id;
                String sql = panel.path("targets").get(0).path("rawQueryText").asText();
                assertTrue(sql.contains("THEN 'drop' ELSE 'add' END AS \"Watch\""), where);
                assertTrue(sql.indexOf("AS \"Watch\"") < sql.lastIndexOf("AS \"Symbol\""), where + ": first");
                Map<String, JsonNode> watch = properties(panel, "Watch");
                JsonNode mapping = watch.get("mappings").get(0).path("options");
                assertEquals("⬜", mapping.path("add").path("text").asText(), where);
                assertEquals("✅", mapping.path("drop").path("text").asText(), where);
                String url = watch.get("links").get(0).path("url").asText();
                assertTrue(url.startsWith(PAGE.get(page.getKey())), where + ": " + url);
                assertTrue(url.contains("${symbol:queryparam}") && url.contains("${__url_time_range}"),
                        where + ": the chart and the range stay as they were");
                assertTrue(url.endsWith("&var-change=${__value.raw}:${__data.fields.Symbol:percentencode}:${__to}"),
                        where + ": " + url);
                assertFalse(watch.get("links").get(0).path("targetBlank").asBoolean(), where);
                checked++;
            }
        }
        assertEquals(11, checked);
    }

    @Test
    @DisplayName("Setups, CAN SLIM and Wedge Pop open the Watchlist on the symbol from the row under their chart")
    void headerLinks() throws IOException {
        Map<String, Integer> rows = Map.of("06-canslim.json", 22, "13-wedge-pop.json", 24, "14-setups.json", 2);
        rows.forEach((page, id) -> {
            try {
                String buttons = panel(page, id).path("options").path("content").asText();
                assertTrue(buttons.contains("<a href=\"/d/stockanalyzer-watchlist/watchlist?${symbol:queryparam}"),
                        page + ": " + buttons);
                assertTrue(buttons.indexOf(">Watchlist</a>") > buttons.indexOf(">CAN SLIM</a>")
                        || page.equals("06-canslim.json"), page);
                assertTrue(HeaderLinkGroupsTest.reaches(dashboard(page), dashboard("05-watchlist.json")), page);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
    }

    // ---- the datasources

    @Test
    @DisplayName("only the watchlist's own file is writable; the database stays read-only to every dashboard")
    void datasources() throws IOException {
        String provisioning = Files.readString(Path.of("grafana", "provisioning", "datasources", "sqlite.yaml"));
        String main = provisioning.substring(0, provisioning.indexOf("- name: Watchlist"));
        String list = provisioning.substring(provisioning.indexOf("- name: Watchlist"));
        assertTrue(main.contains("path: /var/lib/stock-analyzer/stock-analyzer.db"));
        assertTrue(main.contains("pathOptions: \"_pragma=busy_timeout(10000)&_pragma=query_only(1)\""));
        assertTrue(list.contains("uid: " + WATCHLIST));
        assertTrue(list.contains("path: /var/lib/stock-analyzer-watchlist/watchlist.db"));
        assertTrue(list.contains("pathOptions: \"_pragma=busy_timeout(10000)&_pragma=query_only(0)\""));

        String launcher = Files.readString(Path.of("grafana", "run-local.sh"));
        assertTrue(launcher.contains("-e \"s#/var/lib/stock-analyzer-watchlist/watchlist.db#$WATCHLIST_DB#\""));
        assertTrue(launcher.contains("sqlite3 \"$WATCHLIST_DB\" < \"$GRAFANA_DIR/watchlist.sql\""));
        String compose = Files.readString(Path.of("grafana", "docker-compose.yml"));
        assertTrue(compose.contains("- ../data:/var/lib/stock-analyzer:ro"));
        assertTrue(compose.contains("- ../data/watchlist:/var/lib/stock-analyzer-watchlist\n"));

        // Every query that names the watchlist's datasource runs on the watchlist's tables only.
        for (String page : TABLES.keySet()) {
            for (JsonNode variable : dashboard(page).path("templating").path("list")) {
                if (WATCHLIST.equals(variable.path("datasource").path("uid").asText())) {
                    assertTrue(List.of("apply", "watched").contains(variable.path("name").asText()), page);
                }
            }
        }
    }

    // ---- the Watchlist page

    @Test
    @DisplayName("the Watchlist page: the chart of Setups on the left, the stocks on the list on the right")
    void page() throws Exception {
        JsonNode root = dashboard("05-watchlist.json");
        assertEquals("stockanalyzer-watchlist", root.path("uid").asText());
        JsonNode chart = panel("05-watchlist.json", 1);
        JsonNode setups = panel("14-setups.json", 1);
        assertEquals(setups.path("targets"), chart.path("targets"), "the same chart as Setups");
        assertEquals(setups.path("fieldConfig"), chart.path("fieldConfig"));
        assertEquals(setups.path("transformations"), chart.path("transformations"));
        assertEquals(0, chart.path("gridPos").path("x").asInt());
        assertEquals(12, chart.path("gridPos").path("w").asInt(), "the left half");

        JsonNode table = panel("05-watchlist.json", 3);
        assertEquals(12, table.path("gridPos").path("x").asInt(), "the right half");
        assertEquals("-- Mixed --", table.path("datasource").path("uid").asText());
        assertEquals("stock-analyzer-sqlite", table.path("targets").get(0).path("datasource").path("uid").asText());
        assertEquals(WATCHLIST, table.path("targets").get(1).path("datasource").path("uid").asText());
        JsonNode join = table.path("transformations").get(0);
        assertEquals("joinByField", join.path("id").asText());
        assertEquals("inner", join.path("options").path("mode").asText(), "only the stocks on the list");
        assertEquals("Symbol", join.path("options").path("byField").asText());

        // The list's own query, on the watchlist's file: the stocks on it and the day each went on.
        apply("add:ACME:100");
        apply("add:BOLT:100");
        apply("drop:BOLT:100");
        List<String> on = new ArrayList<>();
        try (Statement statement = watchlist.createStatement();
             ResultSet rs = statement.executeQuery(table.path("targets").get(1).path("rawQueryText").asText())) {
            while (rs.next()) {
                on.add(rs.getString("Symbol") + " " + (rs.getString("Added") != null));
            }
        }
        assertEquals(List.of("ACME true"), on);

        // The stocks' readings, on the database: every stock on the list, each once, ticked.
        long acme = new SqliteInstrumentRepository(database).findOrCreate("ACME", "NSE", "CASH");
        new SqliteInstrumentRepository(database).findOrCreate("BOLT", "NSE", "CASH");
        String sql = table.path("targets").get(0).path("rawQueryText").asText()
                .replace("${watched:sqlstring}", "'ACME','-'");
        List<Map<String, Object>> rows = select(sql);
        assertEquals(1, rows.size());
        assertEquals("ACME", rows.getFirst().get("Symbol"));
        assertEquals("drop", rows.getFirst().get("Watch"));
        assertTrue(acme > 0);
    }

    @Test
    @DisplayName("the Watchlist page: what both accounts hold now, at the top right, above the watchlist")
    void heldNow() throws Exception {
        JsonNode held = panel("05-watchlist.json", 6);
        JsonNode list = panel("05-watchlist.json", 3);
        assertEquals("Held now, in both accounts", held.path("title").asText());
        assertEquals(12, held.path("gridPos").path("x").asInt(), "the right half");
        assertEquals(0, held.path("gridPos").path("y").asInt(), "at the top");
        assertEquals(held.path("gridPos").path("h").asInt(), list.path("gridPos").path("y").asInt(), "the watchlist below");
        assertEquals(26, list.path("gridPos").path("y").asInt() + list.path("gridPos").path("h").asInt(),
                "both together as tall as the chart and the notes under it");
        assertEquals(properties(list, "Symbol").get("links"), properties(held, "Symbol").get("links"),
                "a symbol charts the stock on the left");

        // Two accounts. The first holds ACME by its reading, and bought BOLT since; the second holds ACME too, and sold
        // all its CRANE since its reading, so CRANE is held by nobody.
        var instruments = new SqliteInstrumentRepository(database);
        long acme = instruments.findOrCreate("ACME", "NSE", "CASH");
        long bolt = instruments.findOrCreate("BOLT", "NSE", "CASH");
        long crane = instruments.findOrCreate("CRANE", "NSE", "CASH");
        database.inTransaction(connection -> {
            try (Statement statement = connection.createStatement()) {
                for (String profile : List.of("first", "second")) {
                    statement.execute("INSERT INTO account_balance (profile, session_date, cash, source, recorded_at)"
                            + " VALUES ('" + profile + "', '2026-03-04', 1000, 'broker', 0)");
                }
                statement.execute("INSERT INTO account_holding (profile, session_date, symbol, quantity, average_price,"
                        + " market_value, recorded_at) VALUES ('first', '2026-03-04', 'ACME', 10, 100, 1000, 0),"
                        + " ('second', '2026-03-04', 'ACME', 4, 90, 360, 0), ('second', '2026-03-04', 'CRANE', 5, 50, 250, 0)");
                statement.execute("INSERT INTO trade (instrument_id, broker_trade_id, session_date, executed_ts, side,"
                        + " quantity, price, product, charges_source, source, imported_at, profile) VALUES"
                        + " (" + bolt + ", 't1', '2026-03-05', 0, 'BUY', 3, 200, 'CNC', 'none', 'test', 0, 'first'),"
                        + " (" + crane + ", 't2', '2026-03-05', 0, 'SELL', 5, 55, 'CNC', 'none', 'test', 0, 'second')");
                // ACME's last two bars; BOLT has a bar on 03-05 and a live price on 03-06, newer than it.
                statement.execute("INSERT INTO daily_bar (instrument_id, session_date, ts_epoch, close) VALUES"
                        + " (" + acme + ", '2026-03-04', 0, 100), (" + acme + ", '2026-03-05', 0, 110),"
                        + " (" + bolt + ", '2026-03-05', 0, 190)");
                statement.execute("INSERT INTO live_price (exchange, symbol, session_date, ts_epoch, price, previous_close)"
                        + " VALUES ('NSE', 'BOLT', '2026-03-06', 0, 209, 190),"
                        // a live price older than the last bar is not read
                        + " ('NSE', 'ACME', '2026-03-04', 0, 1, 1)");
            }
        });
        String sql = held.path("targets").get(0).path("rawQueryText").asText().replace("${watched:sqlstring}", "'BOLT','-'");
        List<String> rows = new ArrayList<>();
        for (Map<String, Object> row : select(sql)) {
            rows.add(row.get("Watch") + " " + row.get("Account") + " " + row.get("Symbol") + " "
                    + ((Number) row.get("Qty")).intValue() + " @" + row.get("Avg cost") + " " + row.get("Price")
                    + " day " + row.get("Day %") + " gain " + row.get("Gain %"));
        }
        assertEquals(List.of(
                "add first ACME 10 @100.0 110.0 day 10.0 gain 10.0",
                "drop first BOLT 3 @200.0 209.0 day 10.0 gain 4.5",
                "add second ACME 4 @90.0 110.0 day 10.0 gain 22.22"), rows);

        // The Symbol box offers the stocks held as well as the ones on the watchlist.
        String picker = variable("05-watchlist.json", "symbol").path("query").asText()
                .replace("${watched:sqlstring}", "'DUSK','-'");
        instruments.findOrCreate("DUSK", "NSE", "CASH");
        List<String> offered = new ArrayList<>();
        select(picker).forEach(row -> offered.add((String) row.get("__value")));
        assertEquals(List.of("ACME", "BOLT", "DUSK"), offered);
    }

    // ---- The stop-loss table: each held stock's stop beside the account's own stop-loss GTT

    @Test
    @DisplayName("each holding's stop and the GTT prices to set, beside the account's nearest stop-loss GTT, with what to change")
    void stopsBesideGtts() throws Exception {
        JsonNode panel = panel("05-watchlist.json", 7);
        assertEquals(26, panel.path("gridPos").path("y").asInt(), "under the chart and the lists");
        assertEquals(24, panel.path("gridPos").path("w").asInt(), "the page's whole width");
        assertEquals(properties(panel("05-watchlist.json", 6), "Symbol").get("links"),
                properties(panel, "Symbol").get("links"), "a symbol charts the stock above");

        // The first account holds ACME 10 and BOLT 3, the second ACME 4.
        var instruments = new SqliteInstrumentRepository(database);
        instruments.findOrCreate("ACME", "NSE", "CASH");
        instruments.findOrCreate("BOLT", "NSE", "CASH");
        database.inTransaction(connection -> {
            try (Statement statement = connection.createStatement()) {
                for (String profile : List.of("first", "second")) {
                    statement.execute("INSERT INTO account_balance (profile, session_date, cash, source, recorded_at)"
                            + " VALUES ('" + profile + "', '2026-03-04', 1000, 'broker', 0)");
                }
                statement.execute("INSERT INTO account_holding (profile, session_date, symbol, quantity, average_price,"
                        + " market_value, recorded_at) VALUES ('first', '2026-03-04', 'ACME', 10, 700, 7000, 0),"
                        + " ('first', '2026-03-04', 'BOLT', 3, 400, 1200, 0), ('second', '2026-03-04', 'ACME', 4, 650, 2600, 0)");
            }
        });
        var store = new com.stockanalyzer.store.jdbc.SqliteStopLossRepository(database);
        LocalDate before = LocalDate.of(2026, 3, 4);
        LocalDate session = LocalDate.of(2026, 3, 5);
        LocalDate next = LocalDate.of(2026, 3, 6);
        store.saveSuggestions(List.of(
                // an older stop, replaced by the newer session's
                new StopLossRepository.StoredStop("first", "ACME", before, session, 10, 830, 790, 790, 786.05, "swing low"),
                new StopLossRepository.StoredStop("first", "ACME", session, next, 10, 850, 812.35, 810, 805.95, "EMA 20"),
                new StopLossRepository.StoredStop("first", "BOLT", session, next, 3, 470, 444.40, 445, 442.75, "swing low"),
                new StopLossRepository.StoredStop("second", "ACME", session, next, 4, 850, 812.35, 810, 805.95, "EMA 20")));
        store.replaceGtts("first", List.of(
                gtt("g1", "ACME", 10, "DOWN", "SELL", "810", "805.95"),
                gtt("g2", "ACME", 10, "DOWN", "SELL", "700", "696"),
                gtt("g3", "BOLT", 3, "UP", "BUY", "500", "501"),
                gtt("g4", "CRANE", 5, "DOWN", "SELL", "90", "89.5")), 1_000);
        // The second account's GTTs from an earlier reading, and a later one that failed.
        store.replaceGtts("second", List.of(gtt("g5", "ACME", 3, "DOWN", "SELL", "812", "808")), 1_000);
        store.gttReadFailed("second", "Groww said no", 2_000);
        // A new reading replaces the account's GTTs: g9 has gone.
        store.replaceGtts("first", List.of(gtt("g9", "ACME", 10, "DOWN", "SELL", "600", "590")), 500);
        store.replaceGtts("first", List.of(
                gtt("g1", "ACME", 10, "DOWN", "SELL", "810", "805.95"),
                gtt("g2", "ACME", 10, "DOWN", "SELL", "700", "696"),
                gtt("g3", "BOLT", 3, "UP", "BUY", "500", "501"),
                gtt("g4", "CRANE", 5, "DOWN", "SELL", "90", "89.5")), 1_000);

        List<String> rows = new ArrayList<>();
        for (Map<String, Object> row : select(panel.path("targets").get(0).path("rawQueryText").asText())) {
            rows.add(row.get("Account") + " " + row.get("Symbol") + " " + ((Number) row.get("Qty")).intValue()
                    + " stop " + row.get("Stop") + " for " + row.get("For") + " set " + row.get("Set trigger") + "/"
                    + row.get("Set limit") + " gtt " + row.get("GTT trigger") + "/" + row.get("GTT limit") + " x"
                    + row.get("GTT qty") + " more " + row.get("More GTTs") + ": " + row.get("Check")
                    + (String.valueOf(row.get("GTTs read")).endsWith("(last try failed)") ? " (failed)" : ""));
        }
        assertEquals(List.of(
                "first ACME 10 stop 812.35 for 2026-03-06 set 810.0/805.95 gtt 810.0/805.95 x10 more 1: OK",
                "first BOLT 3 stop 444.4 for 2026-03-06 set 445.0/442.75 gtt null/null xnull more null: Set one",
                "first CRANE 0 stop null for null set null/null gtt 90.0/89.5 x5 more null: Not held: cancel it",
                "second ACME 4 stop 812.35 for 2026-03-06 set 810.0/805.95 gtt 812.0/808.0 x3 more null:"
                        + " Change trigger, limit, qty (failed)"), rows);
    }

    private static com.stockanalyzer.client.GttReader.Gtt gtt(String id, String symbol, int quantity, String direction,
                                                               String side, String trigger, String limit) {
        return new com.stockanalyzer.client.GttReader.Gtt(id, symbol, "NSE", quantity, new java.math.BigDecimal(trigger),
                direction, side, "LIMIT", new java.math.BigDecimal(limit), null, null, null);
    }

    // ---- Wedge Pop's pivots on the Setups chart

    @Test
    @DisplayName("Wedge Pop's pivot: a line from the wedge's pivot point while the scan reads it, and every pop's dots")
    void wedgePivots() throws Exception {
        List<DailyBar> bars = new ArrayList<>();
        LocalDate day = LocalDate.of(2026, 3, 2);
        for (int i = 0; i < 60; i++) {
            while (day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY) {
                day = day.plusDays(1);
            }
            bars.add(new DailyBar(day, 100, 102, 98, 101, 1_000));
            day = day.plusDays(1);
        }
        long id = new SqliteInstrumentRepository(database).findOrCreate("WEDGY", "NSE", "CASH");
        new SqliteDailyBarRepository(database).upsert(id, bars, b -> b.date().atTime(9, 15).atZone(IST).toEpochSecond());
        LocalDate oldPivot = bars.get(10).date();
        LocalDate oldPop = bars.get(15).date();
        LocalDate pivot = bars.get(40).date();
        LocalDate pop = bars.get(50).date();
        database.inTransaction(connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.execute("INSERT INTO wedge_pop (instrument_id, pop_date, low_date, low, pivot_date, pivot,"
                        + " top_date, expected_top, pop_close, stop, volume_ratio, gap, end_date, end_reason) VALUES"
                        + " (" + id + ", '" + oldPop + "', '" + bars.get(5).date() + "', 90, '" + oldPivot + "', 101.5,"
                        + " '" + bars.get(0).date() + "', 120, 101.8, 97, 1.6, 0, '" + bars.get(20).date() + "', 'stop'),"
                        + " (" + id + ", '" + pop + "', '" + bars.get(35).date() + "', 95, '" + pivot + "', 101.9,"
                        + " '" + bars.get(0).date() + "', 125, 101.95, 98, 1.8, 0, NULL, NULL)");
                statement.execute("INSERT INTO wedge_pop_run (id, run_at, as_of, scanned) VALUES (1, 1, '"
                        + bars.getLast().date() + "', 1)");
                statement.execute("INSERT INTO wedge_pop_signal (run_id, instrument_id, signal, recent_pop, as_of, close,"
                        + " pivot_date, pivot, pop_date, pop_close, reason) VALUES (1, " + id + ", 'BUY_RANGE', 1, '"
                        + bars.getLast().date() + "', 101, '" + pivot + "', 101.9, '" + pop + "', 101.95, 'invented')");
            }
        });

        for (String page : List.of("14-setups.json", "05-watchlist.json")) {
            List<Map<String, Object>> rows = chart(page, "WEDGY", "daily", "'Wedge Pop pivot'");
            assertEquals(Map.of(oldPivot, 101.5, pivot, 101.9),
                    marked(rows, "Wedge Pop pivot point: the wedge's highest high"), page);
            assertEquals(Map.of(oldPop, 101.8, pop, 101.95), marked(rows, "Wedge Pop pivot: the pop"), page);
            Map<LocalDate, Object> line = marked(rows, "Wedge Pop pivot");
            assertEquals(bars.size() - 40, line.size(), page + ": from the pivot point of the wedge read now");
            assertTrue(line.keySet().stream().noneMatch(d -> d.isBefore(pivot)), page);

            List<Map<String, Object>> off = chart(page, "WEDGY", "daily", "'EMA 10'");
            assertEquals(Map.of(), marked(off, "Wedge Pop pivot"), page + ": not chosen, not drawn");
            assertEquals(Map.of(), marked(off, "Wedge Pop pivot: the pop"), page);
        }
    }

    private List<Map<String, Object>> chart(String page, String symbol, String frame, String overlays)
            throws IOException {
        return select(panel(page, 1).path("targets").get(0).path("rawQueryText").asText()
                .replace("${overlays:sqlstring}", overlays).replace("$symbol", symbol).replace("$frame", frame)
                .replace("$__from/1000", "0").replace("$__to/1000", "9999999999"));
    }

    private static Map<LocalDate, Object> marked(List<Map<String, Object>> rows, String column) {
        Map<LocalDate, Object> marked = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            assertTrue(row.containsKey(column), column);
            if (Objects.nonNull(row.get(column))) {
                marked.put(LocalDate.ofInstant(Instant.ofEpochSecond(((Number) row.get("time")).longValue()), IST),
                        ((Number) row.get(column)).doubleValue());
            }
        }
        return marked;
    }

    // ---- helpers

    private List<Map<String, Object>> select(String sql) {
        return database.read(connection -> {
            List<Map<String, Object>> rows = new ArrayList<>();
            try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
                ResultSetMetaData columns = rs.getMetaData();
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int c = 1; c <= columns.getColumnCount(); c++) {
                        row.put(columns.getColumnLabel(c), rs.getObject(c));
                    }
                    rows.add(row);
                }
            }
            return rows;
        });
    }

    private static JsonNode dashboard(String page) throws IOException {
        return JsonMapper.INSTANCE.readTree(Files.readString(DASHBOARDS.resolve(page)));
    }

    private static JsonNode panel(String page, int id) throws IOException {
        for (JsonNode panel : dashboard(page).path("panels")) {
            if (panel.path("id").asInt() == id) {
                return panel;
            }
        }
        throw new AssertionError(page + ": no panel " + id);
    }

    private static JsonNode variable(String page, String name) throws IOException {
        for (JsonNode variable : dashboard(page).path("templating").path("list")) {
            if (variable.path("name").asText().equals(name)) {
                return variable;
            }
        }
        throw new AssertionError(page + ": no variable " + name);
    }

    private static Map<String, JsonNode> properties(JsonNode panel, String field) {
        Map<String, JsonNode> properties = new LinkedHashMap<>();
        for (JsonNode override : panel.path("fieldConfig").path("overrides")) {
            if (override.path("matcher").path("options").asText().equals(field)) {
                override.path("properties").forEach(p -> properties.put(p.path("id").asText(), p.path("value")));
            }
        }
        assertFalse(properties.isEmpty(), field);
        return properties;
    }
}
