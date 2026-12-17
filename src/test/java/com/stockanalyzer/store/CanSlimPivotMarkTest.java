package com.stockanalyzer.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.stockanalyzer.canslim.CanSlimCriteria;
import com.stockanalyzer.canslim.CanSlimScore;
import com.stockanalyzer.canslim.CanSlimSignal;
import com.stockanalyzer.canslim.DailyBar;
import com.stockanalyzer.canslim.MarketAssessment;
import com.stockanalyzer.canslim.MarketState;
import com.stockanalyzer.canslim.PriceAction;
import com.stockanalyzer.canslim.PriceActionAnalyzer;
import com.stockanalyzer.store.jdbc.SqliteCanSlimRepository;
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
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The pivot marked on the CAN SLIM chart: the day of the high that set it, and the session that closed above it, on heavy
 * volume (a breakout) or light. The bars are invented, and the scan's own analyzer reads them, so the chart is checked
 * against what the scan would store.
 */
class CanSlimPivotMarkTest {

    private static final Path DASHBOARD = Path.of("grafana", "dashboards", "06-canslim.json");
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final String POINT = "Pivot point: the high that set the pivot";
    private static final String HEAVY = "Broke out: closed above the pivot on 1.4× volume or more";
    private static final String LIGHT = "Cleared pivot, light volume: closed above it on under 1.4×";
    private static final String RATIO = "Volume that day, × its 50-day average";
    /** The session of the high that sets the pivot, and the one that closes above it, in {@link #series}. */
    private static final int HIGH = 60;
    private static final int CROSS = 101;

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
    @DisplayName("a light-volume close above the pivot: the high that set it, the line from there, and the session that crossed")
    void clearedOnLightVolume() throws IOException {
        List<DailyBar> bars = series(1_100L, 2);
        PriceAction action = analyze(bars);
        assertEquals(bars.get(CROSS).date(), action.clearedPivot().date(), "the scan reads it as cleared, not broken out");
        save("THIN", bars, action);

        List<Map<String, Object>> rows = rows("THIN", "daily");

        assertEquals(Map.of(bars.get(HIGH).date(), 200.0), marked(rows, POINT));
        assertEquals(Map.of(bars.get(CROSS).date(), 205.0), marked(rows, LIGHT), "at that day's close");
        assertEquals(Map.of(), marked(rows, HEAVY));
        assertEquals(Map.of(bars.get(CROSS).date(), 1.1), marked(rows, RATIO));
        Map<LocalDate, Object> line = marked(rows, "Pivot");
        assertEquals(bars.size() - HIGH, line.size(), "from the high that set it to the latest bar");
        assertTrue(line.keySet().stream().noneMatch(day -> day.isBefore(bars.get(HIGH).date())));
        assertTrue(line.values().stream().allMatch(v -> ((Number) v).doubleValue() == 200.0));
    }

    @Test
    @DisplayName("a close above the pivot on heavy volume is marked as a breakout")
    void brokeOut() throws IOException {
        List<DailyBar> bars = series(3_000L, 2);
        PriceAction action = analyze(bars);
        assertEquals(bars.get(CROSS).date(), action.breakout().date());
        save("LOUD", bars, action);

        List<Map<String, Object>> rows = rows("LOUD", "daily");

        assertEquals(Map.of(bars.get(HIGH).date(), 200.0), marked(rows, POINT));
        assertEquals(Map.of(bars.get(CROSS).date(), 205.0), marked(rows, HEAVY));
        assertEquals(Map.of(), marked(rows, LIGHT));
        assertEquals(Map.of(bars.get(CROSS).date(), 3.0), marked(rows, RATIO));
    }

    @Test
    @DisplayName("a base not yet broken out of has its pivot point, and no crossing")
    void stillBelowThePivot() throws IOException {
        List<DailyBar> bars = series(0L, 0);
        PriceAction action = analyze(bars);
        assertEquals(bars.get(HIGH).date(), action.base().pivotDate());
        save("WAIT", bars, action);

        List<Map<String, Object>> rows = rows("WAIT", "daily");

        assertEquals(Map.of(bars.get(HIGH).date(), 200.0), marked(rows, POINT));
        assertEquals(Map.of(), marked(rows, HEAVY));
        assertEquals(Map.of(), marked(rows, LIGHT));
        assertEquals(Map.of(), marked(rows, RATIO));
    }

    @Test
    @DisplayName("after a breakout the stored pivot date can be a newer base's: the point is still the broken pivot's high")
    void storedDateOfAnotherBase() throws IOException {
        List<DailyBar> bars = series(3_000L, 6);
        PriceAction read = analyze(bars);
        PriceAction.Base newer = new PriceAction.Base(bars.get(CROSS + 3).date(), 212.0, 3, 5.0, 30.0, -2.0,
                PriceAction.Pattern.FLAT_BASE, bars.get(CROSS + 3).date(), 212.0);
        save("TWICE", bars, withBase(read, newer));

        assertEquals(Map.of(bars.get(HIGH).date(), 200.0), marked(rows("TWICE", "daily"), POINT));
    }

    @Test
    @DisplayName("the same high from before a fall deeper than a base may be is not the pivot, as in the scan")
    void equalHighBeforeADeepFall() throws IOException {
        List<DailyBar> bars = series(3_000L, 2);
        // An earlier session at the same 200, then a fall to 100: half off, more than the 35% a base may be.
        bars.set(10, bar(bars.get(10).date(), 195, 200, 193, 197, 1_000));
        for (int i = 11; i < 20; i++) {
            bars.set(i, bar(bars.get(i).date(), 105, 107, 100, 106, 1_000));
        }
        PriceAction action = analyze(bars);
        assertEquals(bars.get(HIGH).date(), new PriceActionAnalyzer(CanSlimCriteria.defaults()).basesIn(bars)
                .getLast().pivotDate(), "the scan takes the later high");
        save("TWIN", bars, action);

        assertEquals(Map.of(bars.get(HIGH).date(), 200.0), marked(rows("TWIN", "daily"), POINT));
    }

    @Test
    @DisplayName("when no bar has the stored high, there is no point and the line runs across the chart")
    void pricesRestated() throws IOException {
        List<DailyBar> bars = series(3_000L, 2);
        PriceAction read = analyze(bars);
        PriceAction.Breakout b = read.breakout();
        save("SPLIT", bars, withBreakout(read,
                new PriceAction.Breakout(b.date(), 199.0, b.volumeRatio(), b.sessionsAgo(), 3.0, 4.0, b.pattern())));

        List<Map<String, Object>> rows = rows("SPLIT", "daily");

        assertEquals(Map.of(), marked(rows, POINT));
        assertEquals(bars.size(), marked(rows, "Pivot").size());
    }

    @Test
    @DisplayName("in weekly candles the marks are on the weeks the days fell in")
    void weekly() throws IOException {
        List<DailyBar> bars = series(1_100L, 2);
        save("THIN", bars, analyze(bars));

        List<Map<String, Object>> rows = rows("THIN", "weekly");

        assertEquals(Map.of(monday(bars.get(HIGH).date()), 200.0), marked(rows, POINT));
        assertEquals(Map.of(monday(bars.get(CROSS).date()), 205.0), marked(rows, LIGHT));
    }

    @Test
    @DisplayName("the marks are large dots named in the legend; the day's volume ratio is read on hover only")
    void styles() throws IOException {
        Map<String, Map<String, JsonNode>> byName = new LinkedHashMap<>();
        for (JsonNode override : panel().path("fieldConfig").path("overrides")) {
            Map<String, JsonNode> properties = new LinkedHashMap<>();
            override.path("properties").forEach(p -> properties.put(p.path("id").asText(), p.path("value")));
            byName.put(override.path("matcher").path("options").asText(), properties);
        }
        for (String name : List.of(POINT, HEAVY, LIGHT)) {
            assertEquals("points", byName.get(name).get("custom.drawStyle").asText(), name);
        }
        assertTrue(byName.get(HEAVY).get("custom.pointSize").asInt() > byName.get("Buy signal").get("custom.pointSize")
                .asInt(), "a buy signal on the breakout day sits inside the breakout dot, and both show");
        Map<String, JsonNode> ratio = byName.get(RATIO);
        assertEquals("transparent", ratio.get("color").path("fixedColor").asText());
        assertEquals("hidden", ratio.get("custom.axisPlacement").asText(), "it must not stretch the price scale");
        assertEquals("suffix:×", ratio.get("unit").asText(), "a unit of its own, so a scale of its own");
        assertTrue(!ratio.get("custom.hideFrom").path("tooltip").asBoolean()
                && !ratio.get("custom.hideFrom").path("viz").asBoolean());
        for (String word : List.of("**pivot point**", "**Broke out**", "**Cleared pivot, light volume**")) {
            assertTrue(PanelHelp.text(panel()).contains(word), word);
        }
    }

    @Test
    @DisplayName("the Setups and Watchlist charts mark CAN SLIM's pivot as its own chart does: the line, its point, the crossing")
    void setupsAndWatchlistCharts() throws IOException {
        Map<String, String> as = Map.of("Pivot", "CAN SLIM pivot",
                POINT, "CAN SLIM pivot point: the high that set it",
                HEAVY, "CAN SLIM pivot: broke out on 1.4× volume or more",
                LIGHT, "CAN SLIM pivot: cleared on under 1.4× volume");
        // Each its own scan: the charts read the latest.
        for (String symbol : List.of("THIN", "LOUD")) {
            List<DailyBar> bars = series(symbol.equals("THIN") ? 1_100L : 3_000L, 2);
            save(symbol, bars, analyze(bars));
            for (String page : List.of("14-setups.json", "05-watchlist.json")) {
                for (String frame : List.of("daily", "weekly")) {
                    List<Map<String, Object>> theirs = rows(symbol, frame);
                    List<Map<String, Object>> ours = chartRows(page, symbol, frame, "'CAN SLIM pivot'");
                    for (Map.Entry<String, String> name : as.entrySet()) {
                        assertEquals(marked(theirs, name.getKey()), marked(ours, name.getValue()),
                                page + " " + symbol + " " + frame + ": " + name.getValue());
                    }
                }
            }
        }
        for (String page : List.of("14-setups.json", "05-watchlist.json")) {
            List<Map<String, Object>> off = chartRows(page, "LOUD", "daily", "'EMA 10'");
            for (String name : as.values()) {
                assertEquals(Map.of(), marked(off, name), page + ": not chosen, not drawn: " + name);
            }
        }
    }

    /** A chart of Setups or the Watchlist (panel 1 of each), with {@code overlays} chosen above it. */
    private List<Map<String, Object>> chartRows(String page, String symbol, String frame, String overlays)
            throws IOException {
        JsonNode chart = null;
        for (JsonNode panel : JsonMapper.INSTANCE.readTree(Files.readString(DASHBOARD.resolveSibling(page)))
                .path("panels")) {
            if (panel.path("id").asInt() == 1) {
                chart = panel;
            }
        }
        String query = chart.path("targets").get(0).path("queryText").asText()
                .replace("${overlays:sqlstring}", overlays).replace("$symbol", symbol).replace("$frame", frame)
                .replace("$__from/1000", "0").replace("$__to/1000", "9999999999");
        return select(query);
    }

    /**
     * A run-up from 100, a high of 200 on session {@link #HIGH}, a flat base below it, and (when {@code crossVolume} is
     * given) a close of 205 on session {@link #CROSS} with that volume, then {@code after} sessions holding above.
     */
    private static List<DailyBar> series(long crossVolume, int after) {
        List<DailyBar> bars = new ArrayList<>();
        LocalDate day = LocalDate.of(2026, 3, 2);
        int count = crossVolume > 0 ? CROSS + 1 + after : CROSS;
        for (int i = 0; i < count; i++) {
            while (day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY) {
                day = day.plusDays(1);
            }
            if (i < HIGH) {
                double close = 100 + i * 1.6;
                bars.add(bar(day, close - 0.5, close + 1, close - 1, close, 1_000));
            } else if (i == HIGH) {
                bars.add(bar(day, 195, 200, 193, 197, 1_000));
            } else if (i < CROSS) {
                double close = 180 + i % 5;
                bars.add(bar(day, close, close + 2, close - 2, close, 1_000));
            } else if (i == CROSS) {
                bars.add(bar(day, 190, 206, 189, 205, crossVolume));
            } else {
                bars.add(bar(day, 205, 208, 203, 206, 1_000));
            }
            day = day.plusDays(1);
        }
        return bars;
    }

    private static DailyBar bar(LocalDate day, double open, double high, double low, double close, long volume) {
        return new DailyBar(day, open, high, low, close, volume);
    }

    private static PriceAction analyze(List<DailyBar> bars) {
        return new PriceActionAnalyzer(CanSlimCriteria.defaults()).analyze(bars);
    }

    private static PriceAction withBase(PriceAction a, PriceAction.Base base) {
        return copy(a, base, a.breakout());
    }

    private static PriceAction withBreakout(PriceAction a, PriceAction.Breakout breakout) {
        return copy(a, a.base(), breakout);
    }

    private static PriceAction copy(PriceAction a, PriceAction.Base base, PriceAction.Breakout breakout) {
        return new PriceAction(a.asOf(), a.sessions(), a.close(), a.previousClose(), a.sma50(), a.sma200(),
                a.averageVolume50(), a.volumeRatio(), a.dryUpRatio(), a.high52w(), a.pctFromHigh(),
                a.upDownVolumeRatio(), a.weightedReturn(), a.advanceFromLowPct(), a.gainOverClimaxWindowPct(), base, breakout,
                a.clearedPivot(), a.fiftyDayBreak(), a.exhaustionDay());
    }

    private void save(String symbol, List<DailyBar> bars, PriceAction action) {
        long id = new SqliteInstrumentRepository(database).findOrCreate(symbol, "NSE", "CASH");
        new SqliteDailyBarRepository(database).upsert(id, bars,
                b -> b.date().atTime(9, 15).atZone(IST).toEpochSecond());
        CanSlimScore score = new CanSlimScore(symbol, CanSlimScore.Source.MARKET,
                new CanSlimScore.Letters(true, false, true, true, true, true, true), 30.0, 25.0, 22.0, 9.0, 0.5, 90,
                action, null, CanSlimSignal.NONE, "invented", Map.of());
        new SqliteCanSlimRepository(database).saveRun(1_794_000_000L, "q", 1,
                new MarketAssessment("IDX", action.asOf(), MarketState.CONFIRMED_UPTREND, 100.0, 95.0, null, 0, "test"),
                Map.of(id, score));
    }

    private static LocalDate monday(LocalDate day) {
        return day.with(DayOfWeek.MONDAY);
    }

    /** The bars that carry {@code column}, by day. */
    private static Map<LocalDate, Object> marked(List<Map<String, Object>> rows, String column) {
        Map<LocalDate, Object> marked = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            assertTrue(row.containsKey(column), column);
            if (Objects.nonNull(row.get(column))) {
                long time = ((Number) row.get("time")).longValue();
                marked.put(LocalDate.ofInstant(Instant.ofEpochSecond(time), IST),
                        ((Number) row.get(column)).doubleValue());
            }
        }
        return marked;
    }

    private static JsonNode panel() throws IOException {
        for (JsonNode panel : JsonMapper.INSTANCE.readTree(Files.readString(DASHBOARD)).path("panels")) {
            if (panel.path("id").asInt() == 20) {
                return panel;
            }
        }
        throw new AssertionError("no panel 20");
    }

    private List<Map<String, Object>> rows(String symbol, String frame) throws IOException {
        return select(panel().path("targets").get(0).path("queryText").asText()
                .replace("$symbol", symbol).replace("$frame", frame));
    }

    private List<Map<String, Object>> select(String query) {
        return database.read(connection -> {
            List<Map<String, Object>> rows = new ArrayList<>();
            try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(query)) {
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
}
