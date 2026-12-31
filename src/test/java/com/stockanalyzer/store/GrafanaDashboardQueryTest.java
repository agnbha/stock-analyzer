package com.stockanalyzer.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.stockanalyzer.util.JsonMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Every query in every provisioned dashboard is run against a real, migrated
 * database. A typo in dashboard SQL should fail the build, not turn into an
 * empty panel nobody investigates.
 */
class GrafanaDashboardQueryTest {

    private static final Path DASHBOARDS = Path.of("grafana", "dashboards");
    private static final long FROM_EPOCH_SECONDS = 1787000000L;
    private static final long TO_EPOCH_SECONDS = 1788300000L;

    @TempDir
    Path directory;

    private Database database;

    @BeforeEach
    void setUp() {
        database = TestDatabase.open(directory);
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    @Test
    @DisplayName("every dashboard panel query is valid SQL against the real schema")
    void everyPanelQueryRuns() throws Exception {
        List<String> failures = new ArrayList<>();
        int checked = 0;

        for (Path file : dashboardFiles()) {
            JsonNode root = JsonMapper.INSTANCE.readTree(Files.readString(file));
            for (String sql : queriesIn(root)) {
                checked++;
                // Template variables are substituted by Grafana before the query
                // runs. Substitute all of them, or a query referencing an unknown
                // one still parses and silently proves nothing. A box with a custom
                // All value is left on All, the way the page opens, and gets that
                // value exactly as written: Grafana does not format it.
                String executable = allPicked(root, sql)
                        // Multi-value variables are interpolated by Grafana with a
                        // format suffix; the SQL form yields a quoted list.
                        .replace("${session:sqlstring}", "'2026-08-27','2026-08-28'")
                        .replace("$candle_size", "1")
                        .replace("$__from/1000", String.valueOf(FROM_EPOCH_SECONDS))
                        .replace("$__to/1000", String.valueOf(TO_EPOCH_SECONDS))
                        // Two accounts ticked: the multi-value form a dashboard sends.
                        .replace("${profile:sqlstring}", "'main','second'")
                        .replace("$symbol", "RELIANCE")
                        .replace("$session", "2026-08-27")
                        // CAN SLIM's chart: the weekly path, the one with more to go wrong.
                        .replace("$frame", "weekly")
                        // Market Watch: two indices picked (a repeated chart gets one).
                        .replace("${index:sqlstring}", "'NIFTY 50','SENSEX'")
                        // Market Watch's charts of one index, the path through its rows.
                        .replace("${scope:sqlstring}", "'NIFTY 50'")
                        .replace("${sector:sqlstring}", "'Chemicals','Unclassified'")
                        // Market Watch's moves by industry: several sessions, the 2% rises.
                        .replace("${moves_range}", "5")
                        .replace("${moves_filter}", "up2")
                        .replace("${moves_near}", "hi5")
                        .replace("${moves_by}", "industry")
                        .replace("${moves_pick:sqlstring}", "'Chemicals|Textiles'")
                        // Liquidity and Float: the amount and the share picked.
                        .replace("$min_value_cr", "8")
                        .replace("$max_float_pct", "25")
                        // Stock Trend's liquidity screen: the box left blank, so the journal stands in.
                        .replace("$max_position", "")
                        // Account Overview: every trade, delivery and intraday.
                        .replace("${product}", "ALL")
                        // Candles and Calls: every CPR level drawn.
                        .replace("${levels:csv}", "r1,r2,r3,pivots,predicted,hl,prevclose,ema10,ema35,ema60,vwap")
                        .replace("$detector", "topk-nonoverlap/highlow/v1")
                        // Setups: two EMAs and the CAN SLIM bases shown, and a close up to 2% under an EMA about to cross it.
                        .replace("${overlays:sqlstring}", "'EMA 10','EMA 50','CAN SLIM bases'")
                        .replace("${near}", "2")
                        // The watchlist: one stock on it, and the '-' that keeps the list from being empty.
                        .replace("${watched:sqlstring}", "'RELIANCE','-'");
                assertFalse(executable.contains("$"),
                        "unsubstituted variable in " + file.getFileName() + ": " + sql);
                try {
                    database.read(connection -> {
                        try (Statement statement = connection.createStatement();
                             ResultSet rs = statement.executeQuery(executable)) {
                            rs.next();
                            return null;
                        }
                    });
                } catch (Exception e) {
                    failures.add(file.getFileName() + ": " + e.getMessage()
                            + System.lineSeparator() + sql);
                }
            }
        }

        assertTrue(checked >= 15, "expected to find the dashboard queries, found " + checked);
        if (!failures.isEmpty()) {
            fail("Dashboard queries failed:" + System.lineSeparator()
                    + String.join(System.lineSeparator() + System.lineSeparator(), failures));
        }
    }

    /**
     * The pages about the market as a whole: no stock's notes or calls belong on them, so they draw none and do not
     * offer to add one.
     */
    private static final Set<String> MARKET_WIDE = Set.of("08-markets.json", "09-institutional.json",
            "10-market-watch.json", "12-announcements.json");
    /** The datasource of the watchlist's own file, which the dashboards write (grafana/watchlist.sql). */
    private static final String WATCHLIST = "stock-analyzer-watchlist";
    /** The Help page: text only, with no stock, no chart and nothing read from the database. */
    private static final String HELP = "15-help.json";

    @Test
    @DisplayName("a market-wide page draws no notes or calls: its built-in layer is off and it has no other")
    void marketWidePagesDrawNoNotes() throws Exception {
        for (String name : MARKET_WIDE) {
            String content = Files.readString(DASHBOARDS.resolve(name));
            JsonNode layers = JsonMapper.INSTANCE.readTree(content).path("annotations").path("list");
            assertEquals(1, layers.size(), name + ": only the built-in layer, kept so Grafana does not add its own");
            assertEquals(1, layers.get(0).path("builtIn").asInt(), name);
            assertFalse(layers.get(0).path("enable").asBoolean(true), name + ": switched off");
            assertTrue(layers.get(0).path("hide").asBoolean(false), name + ": with no switch to turn it on");
            assertFalse(content.contains("trade_note") || content.contains("chart_note"),
                    name + ": reads neither the noted calls nor the notes written on the charts");
        }
    }

    @Test
    @DisplayName("every dashboard with a time chart lets you annotate, and draws the notes tagged for it at once")
    void chartsLetYouAnnotateAndShowTaggedNotes() throws Exception {
        // Grafana offers "Add annotation" on a chart only while its built-in annotation layer is enabled, and only
        // that layer redraws the moment a note is saved. So the built-in layer is the notes layer: switched on,
        // its switch hidden, and filtered by tag instead of by dashboard - so a note made on one chart shows on the
        // others, and in the dashboards with a symbol picker only for the symbol picked. A note that lacks the tag is
        // saved but not drawn, which keeps another symbol's notes off the candles.
        int checked = 0;
        for (Path file : dashboardFiles()) {
            if (MARKET_WIDE.contains(file.getFileName().toString())) {
                continue;
            }
            JsonNode root = JsonMapper.INSTANCE.readTree(Files.readString(file));
            boolean hasTimeChart = false;
            for (JsonNode panel : root.path("panels")) {
                String type = panel.path("type").asText();
                hasTimeChart |= type.equals("timeseries") || type.equals("candlestick");
            }
            if (!hasTimeChart) {
                continue;
            }
            checked++;
            boolean hasSymbol = false;
            for (JsonNode variable : root.path("templating").path("list")) {
                hasSymbol |= variable.path("name").asText().equals("symbol");
            }
            String name = file.getFileName().toString();
            JsonNode builtIn = null;
            for (JsonNode annotation : root.path("annotations").path("list")) {
                if (annotation.path("builtIn").asInt() == 1) {
                    builtIn = annotation;
                }
                String layer = annotation.path("name").asText();
                assertFalse(layer.equals("Buy calls") || layer.equals("Sell calls"),
                        name + ": a separate buy/sell layer would draw every tagged note a second time");
            }
            assertTrue(builtIn != null && builtIn.path("enable").asBoolean(false),
                    name + ": Grafana only offers 'Add annotation' while the built-in annotation layer is enabled");
            assertTrue(builtIn.path("hide").asBoolean(false),
                    name + ": its switch is hidden, because switching it off would stop you annotating");
            assertTrue(builtIn.path("filter").isMissingNode(),
                    name + ": a filter would hide a note you have just saved until the next refresh");
            JsonNode target = builtIn.path("target");
            List<String> tags = new ArrayList<>();
            target.path("tags").forEach(t -> tags.add(t.asText()));
            assertEquals("tags", target.path("type").asText(),
                    name + ": notes must be found by tag, not by dashboard, to show on every dashboard");
            if (hasSymbol) {
                assertEquals(List.of("$symbol"), tags, name + ": with a symbol picker, show the notes tagged with the symbol picked");
                assertFalse(target.path("matchAny").asBoolean(true), name + ": every tag must match, not any");
            } else {
                assertEquals(List.of("BUY", "SELL"), tags, name + ": without one, show the notes tagged BUY or SELL");
                assertTrue(target.path("matchAny").asBoolean(false), name + ": either tag is enough");
            }
        }
        assertTrue(checked >= 5, "expected the dashboards with time charts, found " + checked);
    }

    @Test
    @DisplayName("every dashboard with a time chart also draws the calls noted in the journal, buys and sells apart")
    void chartsShowNotedCalls() throws Exception {
        int checked = 0;
        for (Path file : dashboardFiles()) {
            if (file.getFileName().toString().equals(HELP)) {
                continue;
            }
            if (MARKET_WIDE.contains(file.getFileName().toString())) {
                continue;
            }
            JsonNode root = JsonMapper.INSTANCE.readTree(Files.readString(file));
            if (!root.has("annotations")) {
                continue;
            }
            checked++;
            boolean hasSymbol = false;
            for (JsonNode variable : root.path("templating").path("list")) {
                hasSymbol |= variable.path("name").asText().equals("symbol");
            }
            String name = file.getFileName().toString();
            for (String side : new String[]{"BUY", "SELL"}) {
                JsonNode noted = null;
                for (JsonNode annotation : root.path("annotations").path("list")) {
                    if (annotation.path("name").asText().equals("Noted " + side.toLowerCase() + "s")) {
                        noted = annotation;
                    }
                }
                assertTrue(noted != null, name + ": needs a 'Noted " + side.toLowerCase() + "s' annotation query");
                assertTrue(noted.path("enable").asBoolean(false), name + ": noted " + side + " calls are switched off");
                assertTrue(noted.path("hide").asBoolean(false), name + ": the noted " + side + " calls switch is shown, but there is nothing to choose");
                assertEquals("stock-analyzer-sqlite", noted.path("datasource").path("uid").asText(),
                        name + ": noted calls come from the journal, so from the SQLite datasource");
                JsonNode target = noted.path("target");
                String sql = target.path("queryText").asText();
                assertEquals(sql, target.path("rawQueryText").asText(),
                        name + ": the datasource reads rawQueryText and the editor reads queryText; both must hold the SQL");
                assertTrue(sql.contains("FROM trade_note") && sql.contains("t.side = '" + side + "'"), name + ": " + sql);
                assertTrue(sql.contains("i.symbol = '$symbol'") == hasSymbol, name + (hasSymbol
                        ? ": with a symbol picker, noted calls must be limited to the symbol picked"
                        : ": without one, noted calls must not be limited to a symbol"));
                assertEquals("time", target.path("timeColumns").get(0).asText(), name + ": the time column must be declared");
            }
        }
        assertTrue(checked >= 5, "expected the dashboards with time charts, found " + checked);
    }

    @Test
    @DisplayName("every dashboard with a time chart also draws the notes saved in the journal")
    void chartsDrawSavedNotes() throws Exception {
        int checked = 0;
        for (Path file : dashboardFiles()) {
            if (file.getFileName().toString().equals(HELP)) {
                continue;
            }
            if (MARKET_WIDE.contains(file.getFileName().toString())) {
                continue;
            }
            JsonNode root = JsonMapper.INSTANCE.readTree(Files.readString(file));
            if (!root.has("annotations")) {
                continue;
            }
            checked++;
            boolean hasSymbol = false;
            for (JsonNode variable : root.path("templating").path("list")) {
                hasSymbol |= variable.path("name").asText().equals("symbol");
            }
            JsonNode saved = null;
            for (JsonNode annotation : root.path("annotations").path("list")) {
                if (annotation.path("name").asText().equals("Saved notes")) {
                    saved = annotation;
                }
            }
            String name = file.getFileName().toString();
            assertTrue(saved != null, name + ": needs a 'Saved notes' annotation query");
            assertTrue(saved.path("enable").asBoolean(false) && saved.path("hide").asBoolean(false),
                    name + ": saved notes are drawn, with no switch to show");
            String sql = saved.path("target").path("queryText").asText();
            assertEquals(sql, saved.path("target").path("rawQueryText").asText(), name);
            assertTrue(sql.contains("FROM chart_note") && sql.contains("symbol_source = 'MANUAL'"),
                    name + ": only notes given a symbol by hand, since a tagged one is already drawn by Grafana: " + sql);
            String uid = root.path("uid").asText();
            assertTrue(sql.contains("FROM chart_note_limit l")
                            && sql.contains("instr(',' || l.dashboards || ',', '," + uid + ",') = 0"),
                    name + ": a symbol kept to some charts (chartnotes draw) is drawn here only when this dashboard ("
                            + uid + ") is one of them: " + sql);
            assertTrue(sql.contains("n.symbol = '$symbol'") == hasSymbol, name + (hasSymbol
                    ? ": with a symbol picker, limit to the symbol picked" : ": without one, do not limit to a symbol"));
        }
        assertTrue(checked >= 5, "expected the dashboards with time charts, found " + checked);
    }

    @Test
    @DisplayName("Candles and Calls offers 'Today's trading hours' and no ranges shorter than two days")
    void candlesAndCallsTimePicker() throws Exception {
        JsonNode root = JsonMapper.INSTANCE.readTree(
                Files.readString(DASHBOARDS.resolve("02-candles-and-calls.json")));
        List<String> offered = new ArrayList<>();
        for (JsonNode range : root.path("timepicker").path("quick_ranges")) {
            offered.add(range.path("display").asText());
        }

        assertEquals("Today's trading hours", offered.getFirst());
        for (String minutesOrHours : List.of("Last 5 minutes", "Last 15 minutes", "Last 30 minutes", "Last 1 hour",
                "Last 3 hours", "Last 6 hours", "Last 12 hours", "Last 24 hours")) {
            assertFalse(offered.contains(minutesOrHours),
                    minutesOrHours + " is of no use on a chart of whole sessions");
        }
        assertTrue(offered.contains("Last 2 days") && offered.contains("Last 90 days"), offered.toString());
    }

    @Test
    @DisplayName("every link to another dashboard names one that exists, and the symbol travels with it")
    void dashboardLinksLeadSomewhere() throws Exception {
        Map<String, String> uids = new HashMap<>();
        for (Path file : dashboardFiles()) {
            uids.put(JsonMapper.INSTANCE.readTree(Files.readString(file)).path("uid").asText(), file.getFileName().toString());
        }
        Pattern link = Pattern.compile("\"/d(?:-solo)?/([A-Za-z0-9_-]+)[^\"]*\"");
        int checked = 0;
        for (Path file : dashboardFiles()) {
            Matcher matcher = link.matcher(Files.readString(file));
            while (matcher.find()) {
                checked++;
                assertTrue(uids.containsKey(matcher.group(1)),
                        file.getFileName() + " links to a dashboard that does not exist: " + matcher.group());
            }
        }
        assertTrue(checked >= 4, "expected the links between dashboards, found " + checked);

        // Candles and Calls and Company Details are the same symbol from two sides: each links to the other, from the
        // top of the page or from a row of buttons on it.
        for (String[] pair : new String[][]{{"02-candles-and-calls.json", "stockanalyzer-company"},
                {"07-company-details.json", "stockanalyzer-candles"}}) {
            JsonNode root = JsonMapper.INSTANCE.readTree(Files.readString(DASHBOARDS.resolve(pair[0])));
            boolean carriesSymbol = false;
            for (JsonNode dashboardLink : root.path("links")) {
                carriesSymbol |= dashboardLink.path("url").asText().contains("/d/" + pair[1])
                        && dashboardLink.path("includeVars").asBoolean(false);
            }
            Pattern button = Pattern.compile("href=\"/d/" + pair[1] + "/[^\"]*\\$\\{symbol:queryparam}[^\"]*\"");
            for (JsonNode panel : root.path("panels")) {
                carriesSymbol |= button.matcher(panel.path("options").path("content").asText()).find();
            }
            assertTrue(carriesSymbol, pair[0] + " needs a link to " + pair[1] + " that takes the symbol picked along");
        }
    }

    @Test
    @DisplayName("rupee figures are written out, never abbreviated")
    void rupeesAreNotAbbreviated() throws Exception {
        // Grafana's currencyINR unit scales like any currency: a 52-week high of 1,018 shows as "₹1K" and an EPS of
        // 4,000 as "₹4K". A plain prefix ("prefix:₹") or "locale" with the rupee in the label keeps every digit.
        for (Path file : dashboardFiles()) {
            assertFalse(Files.readString(file).contains("\"currencyINR\""),
                    file.getFileName() + " uses currencyINR, which abbreviates amounts of a thousand and more");
        }
    }

    @Test
    @DisplayName("every time chart declares its time column")
    void timeChartsDeclareTheirTimeColumn() throws Exception {
        // The SQLite datasource returns epoch seconds as a plain number unless the target names the column in
        // timeColumns; a time chart then draws nothing but "Data is missing a time field".
        Pattern selectsTime = Pattern.compile("\\bAS\\s+\"?time\"?(?![\\w\"])", Pattern.CASE_INSENSITIVE);
        int checked = 0;
        for (Path file : dashboardFiles()) {
            JsonNode root = JsonMapper.INSTANCE.readTree(Files.readString(file));
            for (JsonNode panel : root.withArray("panels")) {
                if (!panel.path("type").asText().equals("timeseries")) {
                    continue;
                }
                for (JsonNode target : panel.withArray("targets")) {
                    if (!selectsTime.matcher(target.path("rawQueryText").asText()).find()) {
                        continue;
                    }
                    checked++;
                    boolean declared = false;
                    for (JsonNode column : target.path("timeColumns")) {
                        declared |= column.asText().equals("time");
                    }
                    assertTrue(declared, file.getFileName() + " panel " + panel.path("id").asInt() + " ("
                            + panel.path("title").asText() + ") target " + target.path("refId").asText()
                            + ": selects a time column but does not list it in timeColumns");
                }
            }
        }
        assertTrue(checked >= 10, "expected many time charts, found " + checked);
    }

    @Test
    @DisplayName("dashboards point at the provisioned datasource")
    void dashboardsUseTheProvisionedDatasource() throws Exception {
        for (Path file : dashboardFiles()) {
            if (file.getFileName().toString().equals(HELP)) {
                continue;
            }
            String content = Files.readString(file);
            assertTrue(content.contains("stock-analyzer-sqlite"),
                    file.getFileName() + " must reference the provisioned datasource uid");
            assertFalse(content.contains("\"datasource\": null"),
                    file.getFileName() + " has a panel with no datasource");
        }
    }

    /**
     * Grafana puts a box's custom All value into the query exactly as written: no :sqlstring quotes, no escaping. One
     * that stands in a SQL list must therefore carry its own quotes, or "All" becomes a bare word SQLite reads as a
     * column, and every panel on the page fails with "no such column".
     */
    @Test
    @DisplayName("a custom All value used in SQL is a quoted string, since Grafana puts it in as written")
    void customAllValuesAreQuoted() throws Exception {
        int checked = 0;
        for (Path file : dashboardFiles()) {
            JsonNode root = JsonMapper.INSTANCE.readTree(Files.readString(file));
            for (JsonNode variable : root.path("templating").path("list")) {
                String all = variable.path("allValue").asText("");
                if (!variable.path("includeAll").asBoolean() || all.isEmpty()) {
                    continue;
                }
                checked++;
                assertTrue(all.matches("'[^']*'"), file.getFileName() + ": variable '" + variable.path("name").asText()
                        + "' has the All value " + all + ", which goes into the SQL unquoted; write it as '" + all + "'");
            }
        }
        assertTrue(checked >= 3, "expected Announcements' three boxes with a custom All, found " + checked);
    }

    /** Each box in the dashboard that has a custom All value, put into the SQL the way Grafana does with All picked. */
    private static String allPicked(JsonNode root, String sql) {
        for (JsonNode variable : root.path("templating").path("list")) {
            String all = variable.path("allValue").asText("");
            if (variable.path("includeAll").asBoolean() && !all.isEmpty()) {
                String name = Pattern.quote(variable.path("name").asText());
                sql = sql.replaceAll("\\$\\{" + name + "(:[a-z]+)?\\}", Matcher.quoteReplacement(all));
            }
        }
        return sql;
    }

    @Test
    @DisplayName("template variable queries are plain strings, not query objects")
    void variableQueriesAreStrings() throws Exception {
        // The datasource's metricFindQuery assigns this value straight into its
        // queryText field, which Go declares as a string. An object there fails
        // with "cannot unmarshal object into Go struct field
        // queryModel.queryText of type string" and the dropdown stays empty -
        // while every panel still works, because panels read rawQueryText.
        for (Path file : dashboardFiles()) {
            JsonNode root = JsonMapper.INSTANCE.readTree(Files.readString(file));
            for (JsonNode variable : root.path("templating").path("list")) {
                if (!"query".equals(variable.path("type").asText())) {
                    continue;
                }
                assertTrue(variable.path("query").isTextual(),
                        file.getFileName() + ": variable '" + variable.path("name").asText()
                                + "' must define its query as a string, was "
                                + variable.path("query").getNodeType());
            }
        }
    }

    private static List<Path> dashboardFiles() throws Exception {
        assertTrue(Files.isDirectory(DASHBOARDS), "grafana/dashboards is missing");
        try (Stream<Path> files = Files.list(DASHBOARDS)) {
            List<Path> json = files.filter(path -> path.toString().endsWith(".json")).sorted().toList();
            assertFalse(json.isEmpty(), "no dashboards found");
            return json;
        }
    }

    /** Panel targets plus any template variable that queries the database. */
    private static List<String> queriesIn(JsonNode root) {
        List<String> queries = new ArrayList<>();
        for (JsonNode panel : root.withArray("panels")) {
            for (JsonNode target : panel.withArray("targets")) {
                // The watchlist's queries run on its own file (WatchlistDashboardTest), not on this database.
                if (WATCHLIST.equals(target.path("datasource").path("uid").asText())) {
                    continue;
                }
                if (target.hasNonNull("rawQueryText")) {
                    queries.add(target.get("rawQueryText").asText());
                }
            }
        }
        for (JsonNode variable : root.path("templating").path("list")) {
            // A text box, constant or custom list keeps a value in "query", not SQL.
            if (!variable.path("type").asText("query").equals("query")
                    || WATCHLIST.equals(variable.path("datasource").path("uid").asText())) {
                continue;
            }
            JsonNode query = variable.path("query");
            if (query.isTextual()) {
                queries.add(query.asText());
            } else if (query.hasNonNull("rawQueryText")) {
                queries.add(query.get("rawQueryText").asText());
            }
        }
        return queries;
    }
}
