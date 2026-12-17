package com.stockanalyzer.wedgepop;

import com.fasterxml.jackson.databind.JsonNode;
import com.stockanalyzer.canslim.CompanyProfile;
import com.stockanalyzer.canslim.DailyBar;
import com.stockanalyzer.sector.SectorCatalog;
import com.stockanalyzer.store.Database;
import com.stockanalyzer.store.PanelHelp;
import com.stockanalyzer.store.TestDatabase;
import com.stockanalyzer.store.jdbc.SqliteCompanyProfileRepository;
import com.stockanalyzer.store.jdbc.SqliteDailyBarRepository;
import com.stockanalyzer.store.jdbc.SqliteInstrumentRepository;
import com.stockanalyzer.store.jdbc.SqliteWedgePopRepository;
import com.stockanalyzer.util.JsonMapper;
import com.stockanalyzer.util.MarketClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Wedge Pop scan over a real, migrated database, and the Wedge Pop page's queries over what it stores. The stocks
 * and their bars are made up ({@link WedgeBars}).
 */
class WedgePopServiceTest {

    private static final Path DASHBOARD = Path.of("grafana", "dashboards", "13-wedge-pop.json");
    private static final MarketClock MARKET = MarketClock.nse();
    private static final List<String> ALL_SECTORS = Stream.concat(
            SectorCatalog.standard().sectors().stream().map(SectorCatalog.Sector::name),
            Stream.of("Unclassified")).toList();

    @TempDir
    Path directory;

    private Database database;
    private SqliteInstrumentRepository instruments;
    private SqliteDailyBarRepository dailyBars;

    @BeforeEach
    void setUp() {
        database = TestDatabase.open(directory);
        instruments = new SqliteInstrumentRepository(database);
        dailyBars = new SqliteDailyBarRepository(database);
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    private long stock(String symbol, List<DailyBar> bars) {
        long id = instruments.findOrCreate(symbol, "NSE", "CASH");
        dailyBars.upsert(id, bars, bar -> MARKET.sessionOpenEpoch(bar.date()));
        return id;
    }

    /** The scan at this time of day (IST) on the day of the latest bar given. */
    private WedgePopService.Summary scan(LocalDate day, LocalTime at, int keepRuns) {
        Clock clock = Clock.fixed(day.atTime(at).atZone(ZoneId.of("Asia/Kolkata")).toInstant(), ZoneId.of("UTC"));
        return new WedgePopService(new SqliteWedgePopRepository(database), dailyBars, WedgePopCriteria.defaults(),
                MARKET, clock, new WedgePopService.Settings("CASH", 100, 10, 50_000, 10, keepRuns)).scan();
    }

    private WedgePopService.Summary scanAfterClose(List<DailyBar> latest) {
        return scan(latest.getLast().date(), LocalTime.of(16, 0), 30);
    }

    /** Bars that drift and never drop: nothing to show. */
    private static List<DailyBar> drifting(int sessions) {
        WedgeBars bars = new WedgeBars();
        for (int i = 0; i < sessions; i++) {
            bars.close(100 + (i % 3));
        }
        return bars.build();
    }

    private static List<DailyBar> thin(List<DailyBar> bars) {
        return bars.stream().map(b -> new DailyBar(b.date(), b.open(), b.high(), b.low(), b.close(), 1)).toList();
    }

    @Test
    @DisplayName("each stock that trades enough is read; the signals and every pop are stored, the rest left out by reason")
    void scansAndStores() {
        List<DailyBar> failco = WedgeBars.wedge().pop().close(85).build();
        stock("POPPER", WedgeBars.wedge().pop().build());
        stock("NEARCO", WedgeBars.wedge().close(86).build());
        stock("FAILCO", failco);
        stock("QUIET", drifting(135));
        stock("THIN", thin(WedgeBars.wedge().pop().build()));
        stock("NEWCO", WedgeBars.wedge().build().subList(0, 90));

        WedgePopService.Summary summary = scanAfterClose(failco);

        assertEquals(6, summary.listed());
        assertEquals(4, summary.scanned());
        assertEquals(Map.of("illiquid", 1, "short history", 1), summary.leftOut());
        assertEquals(2, summary.recentPops(), "POPPER, and FAILCO's pop, which has already failed");
        assertEquals(Map.of(WedgePopSignal.BUY_RANGE, 1, WedgePopSignal.NEAR_PIVOT, 1, WedgePopSignal.SELL_FAILED, 1),
                summary.signals());
        assertEquals(List.of("FAILCO", "NEARCO", "POPPER"), strings("SELECT symbol FROM v_wedge_pop_latest ORDER BY symbol"));
        assertEquals(List.of("BUY_RANGE"), strings("SELECT signal FROM v_wedge_pop_latest WHERE symbol = 'POPPER'"));
        assertEquals(2, number("SELECT COUNT(*) FROM wedge_pop"), "a pop each for POPPER and FAILCO");
        assertEquals(List.of("FAILED"), strings("""
                SELECT p.end_reason FROM wedge_pop p JOIN instrument i ON i.id = p.instrument_id WHERE i.symbol = 'FAILCO'"""));
        assertEquals(List.of(failco.getLast().date().toString()), strings("SELECT as_of FROM wedge_pop_run"),
                "the newest bar read");
    }

    @Test
    @DisplayName("every stock read keeps its close and 10-, 20-, 50- and 200-day EMAs, with or without a signal, for Setups")
    void keepsEveryStocksAverages() {
        List<DailyBar> long_ = drifting(260);
        List<DailyBar> quiet = long_.subList(125, 260);
        stock("QUIET", quiet);
        stock("LONG", long_);
        stock("THIN", thin(WedgeBars.wedge().pop().build()));
        scanAfterClose(long_);

        assertEquals(List.of("LONG", "QUIET"), strings("""
                SELECT i.symbol FROM stock_ema e JOIN instrument i ON i.id = e.instrument_id ORDER BY i.symbol"""),
                "both read, neither with a signal; THIN is not read");
        assertEquals(List.of(String.format(java.util.Locale.ROOT, "%.6f|%.6f|%.6f|null",
                        WedgePopAnalyzer.ema(quiet, 10)[134], WedgePopAnalyzer.ema(quiet, 20)[134],
                        WedgePopAnalyzer.ema(quiet, 50)[134])),
                strings("""
                        SELECT printf('%.6f|%.6f|%.6f|', ema10, ema20, ema50) || COALESCE(ema200, 'null')
                        FROM stock_ema e JOIN instrument i ON i.id = e.instrument_id WHERE i.symbol = 'QUIET'"""),
                "as the chart works them out; no 200-day EMA from 135 bars");
        assertEquals(List.of(String.format(java.util.Locale.ROOT, "%.6f", WedgePopAnalyzer.ema(long_, 200)[259])),
                strings("""
                        SELECT printf('%.6f', ema200)
                        FROM stock_ema e JOIN instrument i ON i.id = e.instrument_id WHERE i.symbol = 'LONG'"""));

        stock("QUIET2", quiet);
        scanAfterClose(long_);
        assertEquals(3, number("SELECT COUNT(*) FROM stock_ema"), "replaced by each run");
    }

    @Test
    @DisplayName("a run replaces the pops, and keeps the signals of only the newest runs")
    void replacesAndPrunes() {
        List<DailyBar> popper = WedgeBars.wedge().pop().build();
        long id = stock("POPPER", popper);
        scanAfterClose(popper);
        scan(popper.getLast().date(), LocalTime.of(16, 0), 2);
        dailyBars.upsert(id, List.of(new DailyBar(popper.getLast().date().plusDays(1), 90, 90.5, 84, 84.5, 1000)),
                bar -> MARKET.sessionOpenEpoch(bar.date()));
        scan(popper.getLast().date().plusDays(1), LocalTime.of(16, 0), 2);

        assertEquals(3, number("SELECT COUNT(*) FROM wedge_pop_run"));
        assertEquals(2, number("SELECT COUNT(DISTINCT run_id) FROM wedge_pop_signal"));
        assertEquals(1, number("SELECT COUNT(*) FROM wedge_pop"), "one pop, stored once, with how it ended");
        assertEquals(List.of("FAILED"), strings("SELECT end_reason FROM wedge_pop"));
        assertEquals(List.of("SELL_FAILED"), strings("SELECT signal FROM v_wedge_pop_latest"));
    }

    @Test
    @DisplayName("during the session today's half-formed bar is not read")
    void ignoresTodaysBarBeforeTheClose() {
        List<DailyBar> popper = WedgeBars.wedge().pop().build();
        long id = stock("POPPER", popper);
        LocalDate today = popper.getLast().date().plusDays(1);
        dailyBars.upsert(id, List.of(new DailyBar(today, 90, 90.5, 70, 71, 400)),
                bar -> MARKET.sessionOpenEpoch(bar.date()));

        WedgePopService.Summary summary = scan(today, LocalTime.of(11, 0), 30);

        assertEquals(popper.getLast().date(), summary.asOf());
        assertEquals(List.of("BUY_RANGE"), strings("SELECT signal FROM v_wedge_pop_latest"));
    }

    @Test
    @DisplayName("the page's counts and lists, narrowed by the sectors picked")
    void pageCountsAndLists() throws IOException {
        List<DailyBar> failco = WedgeBars.wedge().pop().close(85).build();
        stock("POPPER", WedgeBars.wedge().pop().build());
        stock("NEARCO", WedgeBars.wedge().close(86).build());
        stock("FAILCO", failco);
        scanAfterClose(failco);
        classify("POPPER", "Chemicals › Specialty Chemicals");

        assertEquals(List.of(2L), column(rows(1, ALL_SECTORS), "Popped"));
        assertEquals(List.of(1L), column(rows(2, ALL_SECTORS), "Near the pivot"));
        assertEquals(List.of(1L), column(rows(3, ALL_SECTORS), "In the buy range"));
        assertEquals(List.of(1L), column(rows(4, ALL_SECTORS), "Sell signals"));
        assertEquals(List.of(0L), column(rows(4, List.of("Chemicals")), "Sell signals"));

        List<Map<String, Object>> setups = rows(10, ALL_SECTORS);
        assertEquals(List.of("POPPER", "NEARCO"), column(setups, "Symbol"), "the buy range first");
        assertEquals(List.of("Chemicals", "Unclassified"), column(setups, "Sector"));
        assertEquals("", setups.get(1).get("Popped on"), "text columns are never null: a null first row breaks the table");
        assertEquals(List.of("FAILCO"), column(rows(11, ALL_SECTORS), "Symbol"));
        assertEquals(List.of("FAILCO", "POPPER"), column(rows(12, ALL_SECTORS), "Symbol"),
                "popped the same day, on the same volume: by symbol");
        assertEquals(List.of("POPPER"), column(rows(10, List.of("Chemicals")), "Symbol"));
    }

    @Test
    @DisplayName("a pullback in a wedge: counted in its own tile, listed last after the buy range and the near pivots, and its "
            + "wedge drawn to the latest bar")
    void pullbackOnThePage() throws IOException {
        List<DailyBar> pulled = WedgeBars.wedge().add(82, 1000).build();
        stock("POPPER", WedgeBars.wedge().pop().build());
        stock("NEARCO", WedgeBars.wedge().close(86).build());
        stock("PULLCO", pulled);
        scanAfterClose(pulled);
        classify("PULLCO", "Chemicals \u203a Specialty Chemicals");

        assertEquals(List.of("PULLBACK"), strings("SELECT signal FROM v_wedge_pop_latest WHERE symbol = 'PULLCO'"));
        assertEquals(List.of(1L), column(rows(6, ALL_SECTORS), "Pulled back"));
        assertEquals(List.of(1L), column(rows(2, ALL_SECTORS), "Near the pivot"), "a pullback is not near the pivot");
        assertEquals(List.of(1L), column(rows(6, List.of("Chemicals")), "Pulled back"));
        assertEquals(List.of(0L), column(rows(6, List.of("Unclassified")), "Pulled back"));
        List<Map<String, Object>> setups = rows(10, ALL_SECTORS);
        assertEquals(List.of("POPPER", "NEARCO", "PULLCO"), column(setups, "Symbol"), "the pullbacks last");
        assertEquals("PULLBACK", setups.get(2).get("Signal"));
        assertTrue(String.valueOf(setups.get(2).get("Why")).startsWith("pulled back "), String.valueOf(setups.get(2).get("Why")));

        List<Map<String, Object>> chart = rows(20, ALL_SECTORS, "PULLCO");
        assertEquals(87 * 1.005, ((Number) chart.getLast().get("Wedge top: the pivot")).doubleValue(), 1e-9,
                "the wedge is drawn up to the latest bar");
        assertEquals(100.5 * 1.005, ((Number) chart.getLast().get("Expected top")).doubleValue(), 1e-9);
    }

    @Test
    @DisplayName("the chart draws the averages the scan used, the wedge up to the pop, the pop, its stop and its expected top")
    void chart() throws IOException {
        List<DailyBar> bars = WedgeBars.wedge().pop().trend(93, 3).build();
        stock("POPPER", bars);
        scanAfterClose(bars);

        List<Map<String, Object>> rows = rows(20, ALL_SECTORS, "POPPER");
        assertEquals(bars.size(), rows.size());
        double[] fast = WedgePopAnalyzer.ema(bars, 10);
        double[] slow = WedgePopAnalyzer.ema(bars, 20);
        for (int i = 0; i < bars.size(); i++) {
            assertEquals(fast[i], ((Number) rows.get(i).get("EMA 10")).doubleValue(), 1e-9, "EMA 10 on bar " + i);
            assertEquals(slow[i], ((Number) rows.get(i).get("EMA 20")).doubleValue(), 1e-9, "EMA 20 on bar " + i);
        }
        assertEquals(null, rows.get(113).get("Wedge top: the pivot"), "before the low");
        assertEquals(87 * 1.005, ((Number) rows.get(114).get("Wedge top: the pivot")).doubleValue(), 1e-9);
        assertEquals(80 * 0.995, ((Number) rows.get(133).get("Wedge bottom: the low")).doubleValue(), 1e-9);
        assertEquals(null, rows.get(134).get("Wedge top: the pivot"), "the box ends the day before the pop");
        assertEquals(90.0, ((Number) rows.get(134).get("Wedge Pop")).doubleValue(), 1e-9);
        assertEquals(3.0, ((Number) rows.get(134).get("Volume that day, × its 50-day average")).doubleValue(), 1e-9);
        for (int i = 134; i < bars.size(); i++) {
            assertEquals(85.5 * 0.995, ((Number) rows.get(i).get("Stop: the pop day's low")).doubleValue(), 1e-9);
            assertEquals(100.5 * 1.005, ((Number) rows.get(i).get("Expected top")).doubleValue(), 1e-9);
        }
        assertEquals(null, rows.get(133).get("Stop: the pop day's low"));

        List<Map<String, Object>> history = rows(21, ALL_SECTORS, "POPPER");
        assertEquals(1, history.size());
        assertEquals("Still on", history.getFirst().get("How"));

        // The chart's volume: colored as on CAN SLIM, and a value on every day for the tooltip.
        for (int i = 0; i < bars.size(); i++) {
            Map<String, Object> day = rows.get(i);
            List<String> colored = KINDS.stream().filter(kind -> day.get(kind) != null).toList();
            assertEquals(1, colored.size(), "one color a bar, bar " + i + ": " + colored);
            assertEquals(bars.get(i).volume(), ((Number) day.get(colored.getFirst())).doubleValue(), 1e-9);
            assertTrue(day.get("Volume color") != null, "the tooltip words every day's color, bar " + i);
            for (String fact : List.of("Volume that day, × its 50-day average", "50-day average volume",
                    "A pop needs: 1.4× that average")) {
                assertEquals(i < 50, day.get(fact) == null, fact + " from bar 50 on, bar " + i);
            }
        }
        Map<String, Object> popDay = rows.get(134);
        // Its range is 5% of the close before, it closes at the top, up, on three times the volume: a bull snort, and the most in 3 months (10).
        assertEquals(3000.0, ((Number) popDay.get("Bull snort (range ≥ 5%, top-third close, up, 3× volume)")).doubleValue(),
                1e-9);
        assertEquals(10L, ((Number) popDay.get("Volume color")).longValue());
        double average = ((Number) popDay.get("50-day average volume")).doubleValue();
        assertEquals(1000.0, average, 1e-9);
        assertEquals(1400.0, ((Number) popDay.get("A pop needs: 1.4× that average")).doubleValue(), 1e-9);
        for (JsonNode override : panel(20).path("fieldConfig").path("overrides")) {
            String name = override.path("matcher").path("options").asText();
            if (name.equals("Volume color")) {
                assertEquals("White: bull snort, highest in 3 months",
                        property(override, "mappings").get(0).path("options").path("10").path("text").asText());
            }
            // A series with gaps shows a neighbouring day's value in the tooltip: the colored bars stay out of it.
            if (KINDS.contains(name)) {
                assertTrue(property(override, "custom.hideFrom").path("tooltip").asBoolean(), name);
            }
        }
    }

    /** The colors of a volume bar, one a day: CAN SLIM's. */
    private static final List<String> KINDS = List.of("Volume, price down", "Volume, price up",
            "Volume ≥ 90th percentile of 20 sessions", "Volume ≤ 10th percentile of 20 sessions",
            "Bull snort (range ≥ 5%, top-third close, up, 3× volume)", "Highest volume in 3 months",
            "Lowest volume in 3 months", "Highest volume in 12 months", "Lowest volume in 12 months");

    @Test
    @DisplayName("the chart colors its volume bars with CAN SLIM's own SQL and colors")
    void volumeColoredAsOnCanSlim() throws IOException {
        JsonNode canSlim = JsonMapper.INSTANCE.readTree(Files.readString(DASHBOARD.resolveSibling("06-canslim.json")));
        JsonNode canSlimChart = null;
        for (JsonNode panel : canSlim.path("panels")) {
            if (panel.path("id").asInt() == 20) {
                canSlimChart = panel;
            }
        }
        String query = canSlimChart.path("targets").get(0).path("queryText").asText();
        String classification = query.substring(query.indexOf("sessions AS ("),
                query.indexOf("  FROM day_facts\n)") + "  FROM day_facts\n)".length());
        Map<String, JsonNode> colors = new LinkedHashMap<>();
        for (JsonNode override : canSlimChart.path("fieldConfig").path("overrides")) {
            String name = override.path("matcher").path("options").asText();
            if (name.startsWith("Volume") || name.startsWith("Bull snort") || name.contains("volume in")
                    || name.startsWith("Q ·") || name.startsWith("Y ·") || name.startsWith("Over 1 million")) {
                colors.put(name, override);
            }
        }
        assertTrue(colors.keySet().containsAll(KINDS), colors.keySet().toString());
        assertEquals(16, colors.size() - 1, "the bars, their cores, the Q and Y dots and the glow: " + colors.keySet());

        for (int id : new int[] {20}) {
            JsonNode panel = panel(id);
            assertTrue(panel.path("targets").get(0).path("queryText").asText().contains(classification),
                    "panel " + id + " works the colors out with CAN SLIM's SQL");
            Map<String, JsonNode> own = new LinkedHashMap<>();
            for (JsonNode override : panel.path("fieldConfig").path("overrides")) {
                own.put(override.path("matcher").path("options").asText(), override);
            }
            for (Map.Entry<String, JsonNode> color : colors.entrySet()) {
                if (color.getKey().equals("Volume that day, × its 50-day average")) {
                    continue;
                }
                JsonNode mine = own.get(color.getKey());
                assertTrue(mine != null, "panel " + id + " draws " + color.getKey());
                for (String property : List.of("color", "custom.drawStyle", "custom.fillOpacity", "custom.barWidthFactor",
                        "custom.pointSize")) {
                    assertEquals(property(color.getValue(), property), property(mine, property),
                            "panel " + id + ", " + color.getKey() + ": " + property);
                }
            }
        }
    }

    @Test
    @DisplayName("under the chart is CAN SLIM's results-and-announcements chart, as it is, with its news layers")
    void newsChartAsOnCanSlim() throws IOException {
        JsonNode canSlim = JsonMapper.INSTANCE.readTree(Files.readString(DASHBOARD.resolveSibling("06-canslim.json")));
        JsonNode theirs = null;
        for (JsonNode panel : canSlim.path("panels")) {
            if (panel.path("id").asInt() == 23) {
                theirs = panel;
            }
        }
        for (String part : List.of("title", "type", "fieldConfig", "options", "targets")) {
            assertEquals(theirs.path(part), panel(23).path(part), part);
        }
        // Each links to its own section of the Help page, which says the same.
        String description = theirs.path("description").asText();
        assertEquals(PanelHelp.withoutLink(description), PanelHelp.withoutLink(panel(23).path("description").asText()));
        assertEquals(PanelHelp.text(theirs).substring(description.length()),
                PanelHelp.text(panel(23)).substring(panel(23).path("description").asText().length()), "the Help sections");
        List<JsonNode> layers = newsLayers(canSlim);
        assertEquals(4, layers.size());
        assertEquals(layers, newsLayers(JsonMapper.INSTANCE.readTree(Files.readString(DASHBOARD))));
    }

    /** The annotation layers drawn on panel 23 alone. */
    private static List<JsonNode> newsLayers(JsonNode dashboard) {
        List<JsonNode> layers = new ArrayList<>();
        for (JsonNode layer : dashboard.path("annotations").path("list")) {
            if (layer.path("filter").path("ids").path(0).asInt() == 23) {
                layers.add(layer);
            }
        }
        return layers;
    }

    private static JsonNode property(JsonNode override, String id) {
        for (JsonNode property : override.path("properties")) {
            if (property.path("id").asText().equals(id)) {
                return property.path("value");
            }
        }
        return null;
    }

    @Test
    @DisplayName("a wedge still forming is drawn from its low to the latest bar, with the expected top ahead of it")
    void chartOfAFormingWedge() throws IOException {
        List<DailyBar> bars = WedgeBars.wedge().build();
        stock("NEARCO", bars);
        scanAfterClose(bars);

        List<Map<String, Object>> rows = rows(20, ALL_SECTORS, "NEARCO");
        Map<String, Object> last = rows.getLast();
        assertEquals(87 * 1.005, ((Number) last.get("Wedge top: the pivot")).doubleValue(), 1e-9);
        assertEquals(100.5 * 1.005, ((Number) last.get("Expected top")).doubleValue(), 1e-9);
        assertEquals(null, last.get("Stop: the pop day's low"), "nothing to stop out of before a pop");
    }

    @Test
    @DisplayName("the page's panels do not overlap, and the three lists share one row: setups, pops, sells")
    void layout() throws IOException {
        JsonNode root = JsonMapper.INSTANCE.readTree(Files.readString(DASHBOARD));
        List<int[]> boxes = new ArrayList<>();
        for (JsonNode panel : root.path("panels")) {
            JsonNode at = panel.path("gridPos");
            int[] box = {at.path("x").asInt(), at.path("y").asInt(), at.path("w").asInt(), at.path("h").asInt()};
            assertTrue(box[0] + box[2] <= 24, panel.path("title").asText());
            for (int[] other : boxes) {
                boolean overlap = box[0] < other[0] + other[2] && other[0] < box[0] + box[2]
                        && box[1] < other[1] + other[3] && other[1] < box[1] + box[3];
                assertFalse(overlap, panel.path("title").asText() + " overlaps another panel");
            }
            boxes.add(box);
        }
        JsonNode setups = panel(10).path("gridPos");
        JsonNode pops = panel(12).path("gridPos");
        JsonNode sells = panel(11).path("gridPos");
        assertEquals(List.of(0, 8, 8, 8, 16, 8), List.of(setups.path("x").asInt(), setups.path("w").asInt(),
                pops.path("x").asInt(), pops.path("w").asInt(), sells.path("x").asInt(), sells.path("w").asInt()));
        assertEquals(setups.path("y").asInt(), pops.path("y").asInt());
        assertEquals(setups.path("y").asInt(), sells.path("y").asInt());
        JsonNode popped = panel(1).path("gridPos");
        assertTrue(panel(3).path("gridPos").path("x").asInt() < popped.path("x").asInt()
                && popped.path("x").asInt() < panel(4).path("gridPos").path("x").asInt(),
                "the Popped tile sits between In the buy range and Sell signals");
        assertEquals("stockanalyzer-wedgepop", root.path("uid").asText());
    }

    private void classify(String symbol, String classification) {
        new SqliteCompanyProfileRepository(database).save(instruments.findOrCreate(symbol, "NSE", "CASH"),
                new CompanyProfile(null, classification, null, null, null, null, null, null, null, null, null, null,
                        null, null, null, null, null, null, null, null, List.of(), List.of(), List.of(), List.of()),
                1_000);
    }

    private static JsonNode panel(int id) throws IOException {
        for (JsonNode panel : JsonMapper.INSTANCE.readTree(Files.readString(DASHBOARD)).path("panels")) {
            if (panel.path("id").asInt() == id) {
                return panel;
            }
        }
        throw new AssertionError("no panel " + id);
    }

    private List<Map<String, Object>> rows(int panel, List<String> sectors) throws IOException {
        return rows(panel, sectors, "POPPER");
    }

    /** A panel's rows with the Sector box on the sectors given and the Symbol box on the symbol, as Grafana sends them. */
    private List<Map<String, Object>> rows(int panel, List<String> sectors, String symbol) throws IOException {
        String picked = sectors.stream().map(name -> "'" + name.replace("'", "''") + "'")
                .collect(Collectors.joining(","));
        String query = panel(panel).path("targets").get(0).path("queryText").asText()
                .replace("${sector:sqlstring}", picked)
                .replace("${watched:sqlstring}", "'-'")
                .replace("$symbol", symbol)
                .replace("$__from/1000", "0")
                .replace("$__to/1000", "9999999999");
        return database.read(connection -> {
            List<Map<String, Object>> rows = new ArrayList<>();
            try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(query)) {
                ResultSetMetaData columns = rs.getMetaData();
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int c = 1; c <= columns.getColumnCount(); c++) {
                        Object value = rs.getObject(c);
                        row.put(columns.getColumnLabel(c), value instanceof Integer n ? Long.valueOf(n) : value);
                    }
                    rows.add(row);
                }
            }
            return rows;
        });
    }

    private static List<Object> column(List<Map<String, Object>> rows, String name) {
        return rows.stream().map(row -> row.get(name)).toList();
    }

    private List<String> strings(String sql) {
        return database.read(connection -> {
            List<String> values = new ArrayList<>();
            try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
                while (rs.next()) {
                    values.add(rs.getString(1));
                }
            }
            return values;
        });
    }

    private long number(String sql) {
        return database.read(connection -> {
            try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
                rs.next();
                return rs.getLong(1);
            }
        });
    }
}
