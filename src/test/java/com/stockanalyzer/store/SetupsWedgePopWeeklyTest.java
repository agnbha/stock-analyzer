package com.stockanalyzer.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.stockanalyzer.store.jdbc.SqliteInstrumentRepository;
import com.stockanalyzer.util.JsonMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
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
 * The Setups and Wedge Pop charts in daily or weekly candles, switched by Daily and Weekly buttons that start the row
 * under each, as on CAN SLIM: a week is one candle at its first session (Monday to Sunday), the first open, the highest
 * high, the lowest low, the last close, the volume summed; the EMAs stay the daily ones, as they stood at the week's last
 * session. The bars and pops are invented.
 */
class SetupsWedgePopWeeklyTest {

    private static final Path SETUPS = Path.of("grafana", "dashboards", "14-setups.json");
    private static final Path WEDGE_POP = Path.of("grafana", "dashboards", "13-wedge-pop.json");
    private static final String ALL = "'EMA 10','EMA 20','EMA 50','EMA 200','CAN SLIM bases','Wedge Pop wedges'";
    private static final Pattern BUTTON = Pattern.compile("<a href=\"([^\"]+)\"[^>]*style=\"([^\"]*)\"[^>]*>([^<]+)</a>");

    private record Bar(LocalDate date, double open, double high, double low, double close, long volume) {
    }

    @TempDir
    Path directory;

    private Database database;
    private SqliteInstrumentRepository instruments;

    @BeforeEach
    void setUp() {
        database = TestDatabase.open(directory);
        instruments = new SqliteInstrumentRepository(database);
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"14-setups.json", "13-wedge-pop.json"})
    @DisplayName("a week is one candle at its first session, and its EMAs are the daily ones at its last session")
    void weeklyCandlesKeepTheDailyEmas(String file) {
        Path dashboard = Path.of("grafana", "dashboards", file);
        List<Bar> days = new ArrayList<>();
        List<LocalDate> dates = weekdays(LocalDate.of(2026, 1, 5), 240);
        dates.remove(LocalDate.of(2026, 1, 26));   // a holiday: that week is four sessions
        for (int i = 0; i < dates.size(); i++) {
            double open = 200 + i + 3 * Math.sin(i);
            double close = 200 + i + 3 * Math.cos(i * 1.7);
            days.add(new Bar(dates.get(i), open, Math.max(open, close) + 1 + i % 3, Math.min(open, close) - 1 - i % 2,
                    close, 10_000 + 100L * i));
        }
        store("STOCK", days);

        List<Map<String, Double>> daily = rows(dashboard, "STOCK", "daily");
        assertEquals(days.size(), daily.size(), "a candle a day");
        assertEquals(daily, rows(dashboard, "STOCK", ""), "a frame that is neither draws days");

        List<List<Bar>> weeks = byWeek(days);
        List<Map<String, Double>> weekly = rows(dashboard, "STOCK", "weekly");
        assertEquals(weeks.size(), weekly.size(), "a candle a week");
        List<String> emas = file.equals("14-setups.json")
                ? List.of("EMA 10", "EMA 20", "EMA 50", "EMA 200") : List.of("EMA 10", "EMA 20");
        int last = -1;
        for (int w = 0; w < weeks.size(); w++) {
            List<Bar> week = weeks.get(w);
            last += week.size();
            Map<String, Double> row = weekly.get(w);
            String what = "the week of " + week.getFirst().date();
            assertEquals(epoch(week.getFirst().date()), row.get("time").longValue(), what + ": at its first session");
            assertEquals(week.getFirst().open(), row.get("open"), 1e-9, what + " open");
            assertEquals(week.stream().mapToDouble(Bar::high).max().orElseThrow(), row.get("high"), 1e-9, what + " high");
            assertEquals(week.stream().mapToDouble(Bar::low).min().orElseThrow(), row.get("low"), 1e-9, what + " low");
            assertEquals(week.getLast().close(), row.get("close"), 1e-9, what + " close");
            assertEquals(week.stream().mapToLong(Bar::volume).sum(), row.get("volume"), 1e-9, what + " volume");
            for (String ema : emas) {
                assertEquals(daily.get(last).get(ema), row.get(ema), what + ": " + ema + " as on its last session");
            }
        }
        assertEquals(4, weeks.get(3).size(), "the holiday week");
        if (file.equals("14-setups.json")) {
            assertNull(weekly.get(38).get("EMA 200"), "the 39th week ends on day 193: fewer than 200 bars");
            assertTrue(weekly.get(40).get("EMA 200") != null, "the 41st ends on day 203");
        }
    }

    @Test
    @DisplayName("on Wedge Pop a pop and its sell mark the week they fell in, at that day's price, and the wedge every week it touches")
    void wedgePopMarksTheirWeek() {
        List<LocalDate> dates = weekdays(LocalDate.of(2026, 3, 2), 30);
        List<Bar> days = new ArrayList<>();
        for (int i = 0; i < dates.size(); i++) {
            days.add(new Bar(dates.get(i), 300 + i, 302 + i, 299 + i, 301 + i, 5000 + 10L * i));
        }
        store("STOCK", days);
        // The wedge runs from day 3 (a Thursday) to the pop on day 12 (a Wednesday); the pop fails on day 21.
        pop("STOCK", dates.get(12), dates.get(3), 290, 310, 340, 313, 311, dates.get(21), "FAILED");

        List<Map<String, Double>> daily = rows(WEDGE_POP, "STOCK", "daily");
        assertEquals(313.0, daily.get(12).get("Wedge Pop"));
        assertEquals(301.0 + 21, daily.get(21).get("Sell: the pop failed"));
        assertEquals(310.0, daily.get(3).get("Wedge top: the pivot"));
        assertNull(daily.get(2).get("Wedge top: the pivot"), "the day before the low");
        assertNull(daily.get(12).get("Wedge top: the pivot"), "the pop day itself is past the wedge");
        assertNull(daily.get(25).get("Volume that day, × its 50-day average"), "under 50 sessions: no ratio");

        List<Map<String, Double>> weekly = rows(WEDGE_POP, "STOCK", "weekly");
        assertEquals(6, weekly.size());
        assertEquals(310.0, weekly.get(0).get("Wedge top: the pivot"), "the low's week: the wedge touches it on Thursday");
        assertEquals(310.0, weekly.get(1).get("Wedge top: the pivot"), "a week inside the wedge");
        assertEquals(313.0, weekly.get(2).get("Wedge Pop"), "the pop marks its week");
        assertEquals(310.0, weekly.get(2).get("Wedge top: the pivot"), "the pop's week is one the wedge touches");
        assertNull(weekly.get(3).get("Wedge top: the pivot"));
        for (int w = 2; w <= 4; w++) {
            assertEquals(311.0, weekly.get(w).get("Stop: the pop day's low"), "the stop while the pop lasts, week " + w);
        }
        assertNull(weekly.get(5).get("Stop: the pop day's low"), "after the failure");
        assertEquals(301.0 + 21, weekly.get(4).get("Sell: the pop failed"), "the failure's week, at that day's close");
        weekly.forEach(row -> assertNull(row.get("Volume that day, × its 50-day average"), "a day's measure, not a week's"));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"14-setups.json", "13-wedge-pop.json"})
    @DisplayName("Daily and Weekly start the row of buttons, keep the page's choices, and a clicked symbol keeps the frame")
    void theButtons(String file) throws IOException {
        JsonNode dashboard = JsonMapper.INSTANCE.readTree(Files.readString(Path.of("grafana", "dashboards", file)));
        Map<String, JsonNode> variables = new LinkedHashMap<>();
        dashboard.path("templating").path("list").forEach(v -> variables.put(v.path("name").asText(), v));
        // The watchlist's three, which only read and write the Watch column, come after them all.
        List<String> names = List.copyOf(variables.keySet());
        assertEquals(List.of("change", "apply", "watched"), names.subList(names.size() - 3, names.size()));
        names = names.subList(0, names.size() - 3);
        assertEquals(List.of("frame", "daily_look", "weekly_look"), names.subList(names.size() - 3, names.size()),
                "the frame before the looks that read it");
        JsonNode frame = variables.get("frame");
        assertEquals(2, frame.path("hide").asInt(), "set by the buttons, not a box at the top");
        assertFalse(frame.path("skipUrlSync").asBoolean(), "the buttons set it in the link");
        assertEquals("daily", frame.path("current").path("value").asText(), "the page opens on days");
        assertTrue(variables.get("daily_look").path("skipUrlSync").asBoolean());
        assertTrue(variables.get("weekly_look").path("skipUrlSync").asBoolean());

        JsonNode chart = null;
        for (JsonNode panel : dashboard.path("panels")) {
            if (panel.path("type").asText().equals("candlestick")) {
                chart = panel;
            }
        }
        assertTrue(chart.path("title").asText().contains("$frame candles"), chart.path("title").asText());
        assertTrue(chart.path("description").asText().contains("**Weekly**"), "the description says how");
        // On Wedge Pop the results chart (23) stands straight under the candles, on the same dates, and the row under it.
        JsonNode above = file.equals("13-wedge-pop.json") ? panelById(dashboard, 23) : chart;
        int under = above.path("gridPos").path("y").asInt() + above.path("gridPos").path("h").asInt();

        String kept = file.equals("14-setups.json")
                ? "setups?${symbol:queryparam}&${sector:queryparam}&${overlays:queryparam}&${near:queryparam}"
                : "wedge-pop?${symbol:queryparam}&${sector:queryparam}";
        JsonNode row = null;
        for (JsonNode panel : dashboard.path("panels")) {
            if (panel.path("type").asText().equals("text") && panel.path("gridPos").path("y").asInt() == under) {
                row = panel;
            }
        }
        Matcher button = BUTTON.matcher(row.path("options").path("content").asText());
        for (String name : List.of("Daily", "Weekly")) {
            assertTrue(button.find(), name);
            assertEquals(name, button.group(3), "Daily, then Weekly, first in the row");
            assertEquals("/d/" + dashboard.path("uid").asText() + "/" + kept + "&var-frame=" + name.toLowerCase()
                    + "&${__url_time_range}", button.group(1), name);
            assertTrue(button.group(2).endsWith("${" + name.toLowerCase() + "_look}"), name + ": its look last");
        }

        String json = dashboard.toString();
        Matcher click = Pattern.compile("/d/" + dashboard.path("uid").asText() + "/[a-z-]+\\?orgId=1&var-symbol=\\$\\{__value\\.raw}[^\"]*")
                .matcher(json);
        int links = 0;
        while (click.find()) {
            links++;
            assertTrue(click.group().contains("&${frame:queryparam}"), click.group());
        }
        assertTrue(links > 0, "the tables chart a clicked symbol here");
    }

    @Test
    @DisplayName("on Setups a Wedge Pop wedge covers every week it touches")
    void setupsWedgeOnItsWeeks() {
        List<LocalDate> dates = weekdays(LocalDate.of(2026, 3, 2), 20);
        List<Bar> days = new ArrayList<>();
        for (int i = 0; i < dates.size(); i++) {
            days.add(new Bar(dates.get(i), 300 + i, 302 + i, 299 + i, 301 + i, 5000));
        }
        store("STOCK", days);
        pop("STOCK", dates.get(12), dates.get(3), 290, 310, 340, 313, 311, null, null);

        List<Map<String, Double>> weekly = rows(SETUPS, "STOCK", "weekly");
        assertEquals(4, weekly.size());
        assertEquals(List.of(310.0, 310.0, 310.0), List.of(weekly.get(0).get("Wedge Pop wedge: the pivot"),
                weekly.get(1).get("Wedge Pop wedge: the pivot"), weekly.get(2).get("Wedge Pop wedge: the pivot")),
                "the low's week, the week inside, and the pop's week");
        assertNull(weekly.get(3).get("Wedge Pop wedge: the pivot"));
        assertEquals(290.0, weekly.get(1).get("Wedge Pop wedge: the low"));
    }

    private static JsonNode panelById(JsonNode dashboard, int id) {
        for (JsonNode panel : dashboard.path("panels")) {
            if (panel.path("id").asInt() == id) {
                return panel;
            }
        }
        throw new AssertionError("no panel " + id);
    }

    private static List<List<Bar>> byWeek(List<Bar> days) {
        Map<LocalDate, List<Bar>> weeks = new LinkedHashMap<>();
        for (Bar day : days) {
            weeks.computeIfAbsent(day.date().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)),
                    monday -> new ArrayList<>()).add(day);
        }
        return new ArrayList<>(weeks.values());
    }

    private static List<LocalDate> weekdays(LocalDate from, int count) {
        List<LocalDate> days = new ArrayList<>();
        for (LocalDate day = from; days.size() < count; day = day.plusDays(1)) {
            if (day.getDayOfWeek() != DayOfWeek.SATURDAY && day.getDayOfWeek() != DayOfWeek.SUNDAY) {
                days.add(day);
            }
        }
        return days;
    }

    private void store(String symbol, List<Bar> days) {
        long instrument = instruments.findOrCreate(symbol, "NSE", "CASH");
        database.inTransaction(connection -> {
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO daily_bar (instrument_id, session_date, ts_epoch, open, high, low, close, volume)
                    VALUES (?,?,?,?,?,?,?,?)""")) {
                for (Bar day : days) {
                    insert.setLong(1, instrument);
                    insert.setString(2, day.date().toString());
                    insert.setLong(3, epoch(day.date()));
                    insert.setDouble(4, day.open());
                    insert.setDouble(5, day.high());
                    insert.setDouble(6, day.low());
                    insert.setDouble(7, day.close());
                    insert.setLong(8, day.volume());
                    insert.addBatch();
                }
                insert.executeBatch();
            }
        });
    }

    private void pop(String symbol, LocalDate popDate, LocalDate lowDate, double low, double pivot, double top,
                     double popClose, double stop, LocalDate endDate, String endReason) {
        long instrument = instruments.findOrCreate(symbol, "NSE", "CASH");
        database.inTransaction(connection -> {
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO wedge_pop (instrument_id, pop_date, low_date, low, pivot_date, pivot, top_date,
                                           expected_top, pop_close, stop, volume_ratio, gap, end_date, end_reason)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1.6, 0, ?, ?)""")) {
                insert.setLong(1, instrument);
                insert.setString(2, popDate.toString());
                insert.setString(3, lowDate.toString());
                insert.setDouble(4, low);
                insert.setString(5, lowDate.toString());
                insert.setDouble(6, pivot);
                insert.setString(7, lowDate.minusDays(30).toString());
                insert.setDouble(8, top);
                insert.setDouble(9, popClose);
                insert.setDouble(10, stop);
                insert.setString(11, endDate == null ? null : endDate.toString());
                insert.setString(12, endReason);
                insert.executeUpdate();
            }
        });
    }

    /** The chart's rows for the symbol in the frame given, oldest first, each column by the name the chart shows. */
    private List<Map<String, Double>> rows(Path file, String symbol, String frame) {
        String sql;
        try {
            JsonNode chart = null;
            for (JsonNode panel : JsonMapper.INSTANCE.readTree(Files.readString(file)).path("panels")) {
                if (panel.path("type").asText().equals("candlestick")) {
                    chart = panel;
                }
            }
            sql = chart.path("targets").get(0).path("rawQueryText").asText();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        String query = sql.replace("$symbol", symbol).replace("$frame", frame).replace("${overlays:sqlstring}", ALL)
                .replace("$__from/1000", "0").replace("$__to/1000", "4000000000");
        return database.read(connection -> {
            List<Map<String, Double>> rows = new ArrayList<>();
            try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(query)) {
                ResultSetMetaData columns = rs.getMetaData();
                while (rs.next()) {
                    Map<String, Double> row = new LinkedHashMap<>();
                    for (int c = 1; c <= columns.getColumnCount(); c++) {
                        Object value = rs.getObject(c);
                        row.put(columns.getColumnLabel(c), value == null ? null : ((Number) value).doubleValue());
                    }
                    rows.add(row);
                }
            }
            return rows;
        });
    }

    private static long epoch(LocalDate date) {
        return date.atTime(9, 15).atZone(ZoneId.of("Asia/Kolkata")).toEpochSecond();
    }
}
