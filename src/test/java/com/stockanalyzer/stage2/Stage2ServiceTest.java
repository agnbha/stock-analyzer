package com.stockanalyzer.stage2;

import com.fasterxml.jackson.databind.JsonNode;
import com.stockanalyzer.canslim.DailyBar;
import com.stockanalyzer.store.Database;
import com.stockanalyzer.store.TestDatabase;
import com.stockanalyzer.store.jdbc.SqliteDailyBarRepository;
import com.stockanalyzer.store.jdbc.SqliteInstrumentRepository;
import com.stockanalyzer.store.jdbc.SqliteStage2Repository;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.IntToDoubleFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Stage 2 scan over a real, migrated database, and the queries of the Stage 2 page, Setups and the Watchlist over
 * what it stores. The stocks and their bars are made up.
 */
class Stage2ServiceTest {

    private static final MarketClock MARKET = MarketClock.nse();
    private static final int SESSIONS = 200;
    private static final LocalDate FIRST = LocalDate.of(2026, 1, 1);
    private static final LocalDate LAST = FIRST.plusDays(SESSIONS - 1);
    private static final Path DASHBOARDS = Path.of("grafana", "dashboards");

    @TempDir
    Path directory;

    private Database database;
    private SqliteInstrumentRepository instruments;
    private SqliteDailyBarRepository dailyBars;
    private final Map<String, Long> ids = new LinkedHashMap<>();

    @BeforeEach
    void setUp() {
        database = TestDatabase.open(directory);
        instruments = new SqliteInstrumentRepository(database);
        dailyBars = new SqliteDailyBarRepository(database);
        // ROCKET climbs 1% a session: the highest MDTs, extended far above its 10-day EMA. DIPPER and RISER climb a rupee
        // a session; on the last DIPPER closes a little higher, but its low comes down to its 20-day EMA, while RISER's low stays
        // over its 10-day, its close within 3%. FLAT never moves (its EMAs are level, not stacked); FALLER falls;
        // SPLITTER halves on session 150, so it has no MDT to rank by.
        stock("ROCKET", i -> 100 * Math.pow(1.01, i), null);
        stock("DIPPER", i -> i == SESSIONS - 1 ? 300.5 : 100.0 + i, 285.0);
        stock("RISER", i -> 100.0 + i, null);
        stock("FLAT", i -> 100.0, null);
        stock("FALLER", i -> 400.0 - i, null);
        stock("SPLITTER", i -> i < 150 ? 100.0 + i : (100.0 + i) / 2, null);
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    /** A stock's bars: the close given, the high a rupee over it, the low half a rupee under (or {@code lastLow}). */
    private void stock(String symbol, IntToDoubleFunction close, Double lastLow) {
        long id = instruments.findOrCreate(symbol, "NSE", "CASH");
        ids.put(symbol, id);
        List<DailyBar> bars = new ArrayList<>();
        for (int i = 0; i < SESSIONS; i++) {
            double c = close.applyAsDouble(i);
            double low = i == SESSIONS - 1 && lastLow != null ? lastLow : c - 0.5;
            bars.add(new DailyBar(FIRST.plusDays(i), c, c + 1, low, c, 1_000_000));
        }
        dailyBars.upsert(id, bars, bar -> MARKET.sessionOpenEpoch(bar.date()));
    }

    private Stage2Service service(LocalTime at, int top, int keepRuns) {
        Clock clock = Clock.fixed(LAST.atTime(at).atZone(MARKET.zone()).toInstant(), MARKET.zone());
        return new Stage2Service(new SqliteStage2Repository(database), new SqliteWedgePopRepository(database), dailyBars,
                MARKET, clock, new Stage2Service.Settings("CASH", 150, 1, 0, 10, top, 1, 3, keepRuns));
    }

    @Test
    @DisplayName("in Stage 2: the top by MDT and by MDT30, over stacked EMAs; each stock where it stands against them")
    void scan() {
        Stage2Service.Summary summary = service(LocalTime.of(18, 0), 3, 250).scan(0);

        assertEquals(LAST, summary.asOf());
        assertEquals(5, summary.ranked(), "every stock but SPLITTER has both MDTs");
        assertEquals(List.of("DIPPER", "RISER", "ROCKET"), List.copyOf(new TreeMap<>(summary.members()).keySet()),
                "FLAT is fourth and its EMAs are level; FALLER is last");
        assertEquals(Stage2Signal.IN_STAGE2, summary.members().get("ROCKET").signal());
        assertEquals(Stage2Signal.AT_EMA20, summary.members().get("DIPPER").signal());
        assertEquals(Stage2Signal.NEAR_EMA10, summary.members().get("RISER").signal());
        assertEquals(1, summary.members().get("ROCKET").mdtRank());
        assertEquals(1, summary.members().get("ROCKET").mdt30Rank());
        assertEquals(2, summary.members().get("DIPPER").mdtRank());
        assertEquals(2, summary.members().get("DIPPER").mdt30Rank(), "level with RISER a month back: the better rank");
        assertEquals(2, summary.members().get("RISER").mdt30Rank());
        assertEquals(3, summary.members().get("RISER").mdtRank());
        Stage2Reading dipper = summary.members().get("DIPPER");
        assertEquals(20, dipper.standing().pivotEma());
        assertEquals(dipper.measures().ema20(), dipper.standing().pivot(), 1e-12);
        assertEquals(285, dipper.measures().low());

        // The top 2: RISER is third by MDT, so out.
        assertEquals(List.of("DIPPER", "ROCKET"),
                List.copyOf(new TreeMap<>(service(LocalTime.of(18, 0), 2, 250).scan(0).members()).keySet()));
        assertEquals(1L, single("SELECT COUNT(*) FROM stage2_run"), "the session read again replaces its run");
        assertEquals(2L, single("SELECT COUNT(*) FROM v_stage2_latest"));
    }

    @Test
    @DisplayName("before the close, today's half-made bar is not read: the scan is as of the session before")
    void beforeTheClose() {
        Stage2Service.Summary summary = service(LocalTime.of(11, 0), 3, 250).scan(0);
        assertEquals(LAST.minusDays(1), summary.asOf());
        assertEquals(Stage2Signal.NEAR_EMA10, summary.members().get("DIPPER").signal(), "its dip is today's");
    }

    @Test
    @DisplayName("backfill reads the sessions before that are not stored yet; the oldest runs go past keepRuns")
    void backfill() {
        Stage2Service.Summary summary = service(LocalTime.of(18, 0), 3, 250).scan(5);
        assertEquals(5, summary.sessionsBackfilled());
        assertEquals(6L, single("SELECT COUNT(*) FROM stage2_run"));
        assertEquals(LAST.toString(), single("SELECT MAX(as_of) FROM v_stage2_latest"));
        // DIPPER was near its 10-day EMA each session before, and at its 20-day on the last.
        assertEquals(List.of("NEAR_EMA10", "NEAR_EMA10", "NEAR_EMA10", "NEAR_EMA10", "NEAR_EMA10", "AT_EMA20"),
                column("SELECT signal FROM stage2_stock WHERE instrument_id = " + ids.get("DIPPER") + " ORDER BY as_of"));

        assertEquals(0, service(LocalTime.of(18, 0), 3, 250).scan(5).sessionsBackfilled(), "all stored already");
        service(LocalTime.of(18, 0), 3, 4).scan(0);
        assertEquals(4L, single("SELECT COUNT(*) FROM stage2_run"));
        assertEquals(LAST.minusDays(3).toString(), single("SELECT MIN(as_of) FROM stage2_run"));
        assertEquals(0L, single("SELECT COUNT(*) FROM stage2_stock WHERE run_id NOT IN (SELECT id FROM stage2_run)"));
    }

    // ---- The pages

    @Test
    @DisplayName("the Stage 2 page: the pullbacks with their pivot, the rest, the counts and each stock's sessions")
    void page() throws IOException {
        service(LocalTime.of(18, 0), 3, 250).scan(5);
        JsonNode page = dashboard("16-stage-2.json");

        List<Map<String, Object>> pullbacks = select(sql(panel(page, 10), "DIPPER"));
        assertEquals(List.of("DIPPER"), pullbacks.stream().map(r -> r.get("Symbol")).toList());
        Map<String, Object> dipper = pullbacks.getFirst();
        assertEquals("EMA 20", dipper.get("Pulled back to"));
        assertEquals(285.0, dipper.get("Low"));
        double pivot = ((Number) dipper.get("Pivot")).doubleValue();
        assertEquals(Math.round((285 / pivot - 1) * 1000) / 10.0, ((Number) dipper.get("Low vs pivot %")).doubleValue(), 1e-9);
        assertEquals(6, ((Number) dipper.get("Sessions in Stage 2")).intValue(), "every session stored");

        List<Map<String, Object>> rest = select(sql(panel(page, 11), "DIPPER"));
        assertEquals(List.of("RISER", "ROCKET"), rest.stream().map(r -> r.get("Symbol")).toList(), "near first");
        assertEquals(List.of("Near EMA 10", "Extended"), rest.stream().map(r -> r.get("Stage 2")).toList());

        assertEquals(1L, single(sql(panel(page, 41), "DIPPER")));
        assertEquals(1L, single(sql(panel(page, 42), "DIPPER")));
        assertEquals(3L, single(sql(panel(page, 43), "DIPPER")));

        // The Sector box: DIPPER alone in Chemicals, the others not read yet.
        execute("INSERT INTO company_profile (instrument_id, fetched_at, sector_code) VALUES (" + ids.get("DIPPER")
                + ", 1, 'IN0101')");
        String all = "SELECT name FROM sector UNION SELECT 'Unclassified'";
        assertEquals(List.of("DIPPER"), select(sql(panel(page, 10), "DIPPER").replace(all, "'Chemicals'")).stream().map(r -> r.get("Symbol")).toList());
        assertEquals(List.of(), select(sql(panel(page, 11), "DIPPER").replace(all, "'Chemicals'")).stream().map(r -> r.get("Symbol")).toList());
        assertEquals(List.of("RISER", "ROCKET"), select(sql(panel(page, 11), "DIPPER").replace(all, "'Unclassified'")).stream().map(r -> r.get("Symbol")).toList());
        assertEquals(1L, single(sql(panel(page, 41), "DIPPER").replace(all, "'Chemicals'")));
        assertEquals(0L, single(sql(panel(page, 42), "DIPPER").replace(all, "'Chemicals'")));
        assertEquals(1L, single(sql(panel(page, 43), "DIPPER").replace(all, "'Chemicals'")));
        assertEquals(3L, single(sql(panel(page, 43), "DIPPER")), "All: every one");
        for (String symbol : List.of("DIPPER", "RISER")) {
            execute("INSERT INTO stock_ema (instrument_id, as_of, close, ema10, ema20, ema50, ema200) VALUES ("
                    + ids.get(symbol) + ", '" + LAST + "', 100, 100, 100, 100, 100)");
        }
        String symbols = null;
        for (JsonNode variable : page.path("templating").path("list")) {
            if (variable.path("name").asText().equals("symbol")) {
                symbols = variable.path("query").asText();
            }
        }
        assertEquals("DIPPER", select(symbols.replace("${sector:sqlstring}", "'Chemicals'")).getFirst().get("__value"));
        assertEquals(1, select(symbols.replace("${sector:sqlstring}", "'Chemicals'")).size());
        assertEquals(2, select(symbols.replace("${sector:sqlstring}", all)).size());

        List<Map<String, Object>> history = select(sql(panel(page, 12), "DIPPER"));
        assertEquals(6, history.size());
        assertEquals(LAST.toString(), history.getFirst().get("Session"), "newest first");
        assertEquals("Pullback to EMA 20", history.getFirst().get("Stage 2"));

        // Out of Stage 2 for a session: the count starts again after it.
        execute("DELETE FROM stage2_stock WHERE instrument_id = " + ids.get("DIPPER") + " AND as_of = '"
                + LAST.minusDays(2) + "'");
        assertEquals(2, ((Number) select(sql(panel(page, 10), "DIPPER")).getFirst().get("Sessions in Stage 2")).intValue());

        // The chart: a dot at the low of the session it pulled back, and only when chosen.
        List<Map<String, Object>> chart = select(sql(panel(page, 1), "DIPPER"));
        List<Object> dots = chart.stream().map(r -> r.get("Stage 2 pullback: the low at an EMA"))
                .filter(java.util.Objects::nonNull).toList();
        assertEquals(List.of(285.0), dots);
        assertTrue(select(sql(panel(page, 1), "DIPPER").replace("'Stage 2 pullbacks' IN ('EMA 10','EMA 20','EMA 50','Stage 2 pullbacks')", "0"))
                .stream().allMatch(r -> r.get("Stage 2 pullback: the low at an EMA") == null));
    }

    @Test
    @DisplayName("Setups lists every Stage 2 stock, pullbacks first, and the Watchlist shows its reading")
    void setupsAndWatchlist() throws IOException {
        service(LocalTime.of(18, 0), 3, 250).scan(0);
        for (String symbol : List.of("ROCKET", "DIPPER", "RISER", "FLAT")) {
            execute("INSERT INTO stock_ema (instrument_id, as_of, close, ema10, ema20, ema50, ema200) VALUES ("
                    + ids.get(symbol) + ", '" + LAST + "', 100, 90, 90, 90, 90)");
        }
        List<Map<String, Object>> setups = select(sql(panel(dashboard("14-setups.json"), 3), "DIPPER"));
        assertEquals(List.of("DIPPER", "RISER", "ROCKET"), setups.stream().map(r -> r.get("Symbol")).toList(),
                "a pullback, near the 10-day, extended; FLAT is in no setup");
        assertEquals(List.of("Pullback to EMA 20", "Near EMA 10", "Stage 2, extended"),
                setups.stream().map(r -> r.get("Stage 2")).toList());
        assertTrue(setups.getFirst().get("Stage 2 pivot") instanceof Number);

        Map<Object, Object> byRs = new TreeMap<>();
        execute("INSERT INTO canslim_run (id, run_at, screened, evaluated, market_state) VALUES (1, 1, 0, 0, 'CONFIRMED_UPTREND')");
        for (String symbol : List.of("DIPPER", "FLAT")) {
            execute("INSERT INTO stock_rs (instrument_id, run_id, as_of, rs_rating, weighted_return) VALUES ("
                    + ids.get(symbol) + ", 1, '" + LAST + "', 90, 10)");
        }
        select(sql(panel(dashboard("14-setups.json"), 4), "DIPPER")).forEach(r -> byRs.put(r.get("Symbol"), r.get("Stage 2")));
        assertEquals("Pullback to EMA 20", byRs.get("DIPPER"));
        assertNull(byRs.get("FLAT"));

        List<Map<String, Object>> watched = select(sql(panel(dashboard("05-watchlist.json"), 3), "DIPPER"));
        Map<Object, Map<String, Object>> bySymbol = new TreeMap<>();
        watched.forEach(r -> bySymbol.put(r.get("Symbol"), r));
        assertEquals("Pullback to EMA 20", bySymbol.get("DIPPER").get("Stage 2"));
        assertNull(bySymbol.get("FLAT").get("Stage 2"));
        assertNull(bySymbol.get("FLAT").get("vs Stage 2 pivot %"));
    }

    // ---- Helpers

    private static JsonNode dashboard(String name) throws IOException {
        return JsonMapper.INSTANCE.readTree(Files.readString(DASHBOARDS.resolve(name)));
    }

    private static JsonNode panel(JsonNode dashboard, int id) {
        for (JsonNode panel : dashboard.path("panels")) {
            if (panel.path("id").asInt() == id) {
                return panel;
            }
        }
        throw new AssertionError("no panel " + id);
    }

    private static String sql(JsonNode panel, String symbol) {
        JsonNode query = panel.path("targets").get(0);
        String raw = query.path("rawQueryText").asText();
        assertEquals(raw, query.path("queryText").asText());
        String sql = raw.replace("${sector:sqlstring}", "SELECT name FROM sector UNION SELECT 'Unclassified'")
                .replace("${watched:sqlstring}", "'ROCKET','DIPPER','RISER','FLAT'")
                .replace("${overlays:sqlstring}", "'EMA 10','EMA 20','EMA 50','Stage 2 pullbacks'")
                .replace("${near}", "2").replace("$frame", "daily").replace("$symbol", symbol)
                .replace("$__from/1000", "0").replace("$__to/1000", "9999999999");
        assertFalse(sql.contains("$"), sql);
        return sql;
    }

    private void execute(String sql) {
        database.inTransaction(connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate(sql);
            }
        });
    }

    private Object single(String sql) {
        return database.read(connection -> {
            try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
                rs.next();
                Object value = rs.getObject(1);
                return value instanceof Integer i ? Long.valueOf(i) : value;
            }
        });
    }

    private List<Object> column(String sql) {
        return select(sql).stream().map(r -> r.values().iterator().next()).toList();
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
