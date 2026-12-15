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
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every daily and weekly candle chart says, on hover, how far each candle closed from the one before it. The bars are
 * invented.
 */
class CandleChangeTest {

    private static final String FIELD = "Change since last close";
    private static final Path DASHBOARDS = Path.of("grafana", "dashboards");
    /** Each chart: its file, its panel, and whether it has Daily and Weekly frames. */
    private static final List<Object[]> CHARTS = List.of(
            new Object[]{"06-canslim.json", 20, true},
            new Object[]{"13-wedge-pop.json", 20, true},
            new Object[]{"14-setups.json", 1, true},
            new Object[]{"04-stock-trend.json", 10, false},
            new Object[]{"02-candles-and-calls.json", 11, false});

    @TempDir
    Path directory;

    private Database database;
    private final List<LocalDate> days = new ArrayList<>();
    private final List<Double> closes = new ArrayList<>();

    @BeforeEach
    void setUp() {
        database = TestDatabase.open(directory);
        long id = new SqliteInstrumentRepository(database).findOrCreate("STOCK", "NSE", "CASH");
        for (LocalDate day = LocalDate.of(2026, 6, 1); days.size() < 40; day = day.plusDays(1)) {
            if (day.getDayOfWeek() != DayOfWeek.SATURDAY && day.getDayOfWeek() != DayOfWeek.SUNDAY) {
                days.add(day);
                closes.add(100 + 10 * Math.sin(days.size() / 3.0));
            }
        }
        database.inTransaction(connection -> {
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO daily_bar (instrument_id, session_date, ts_epoch, open, high, low, close, volume)
                    VALUES (?,?,?,?,?,?,?,?)""")) {
                for (int i = 0; i < days.size(); i++) {
                    insert.setLong(1, id);
                    insert.setString(2, days.get(i).toString());
                    insert.setLong(3, epoch(days.get(i)));
                    insert.setDouble(4, closes.get(i) - 1);
                    insert.setDouble(5, closes.get(i) + 2);
                    insert.setDouble(6, closes.get(i) - 2);
                    insert.setDouble(7, closes.get(i));
                    insert.setLong(8, 1000 + i);
                    insert.addBatch();
                }
                insert.executeBatch();
            }
        });
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    @Test
    @DisplayName("each candle's change is from the close of the candle before it, a day's or a week's, even the first drawn")
    void changeFromThePreviousClose() throws IOException {
        for (Object[] chart : CHARTS) {
            for (String frame : (boolean) chart[2] ? List.of("daily", "weekly") : List.of("")) {
                // From the third week on: the first candle drawn still has the one before it to compare with.
                List<Map<String, Double>> rows = rows((String) chart[0], (int) chart[1], frame, days.get(10));
                String what = chart[0] + " " + frame;
                assertTrue(rows.size() > 3, what);
                for (int i = 1; i < rows.size(); i++) {
                    double before = rows.get(i - 1).get("close");
                    double expected = Math.round(10000.0 * (rows.get(i).get("close") - before) / before) / 100.0;
                    assertEquals(expected, rows.get(i).get(FIELD), 1e-9, what + " candle " + i);
                }
                if (!chart[0].equals("06-canslim.json") && !chart[0].equals("04-stock-trend.json")) {
                    assertNotNull(rows.getFirst().get(FIELD), what + ": the first candle drawn has one too");
                }
            }
        }
        List<Map<String, Double>> daily = rows("06-canslim.json", 20, "daily", days.getFirst());
        assertNull(daily.getFirst().get(FIELD), "the first bar held has nothing before it");
        assertEquals(Math.round(10000.0 * (closes.get(5) - closes.get(4)) / closes.get(4)) / 100.0,
                daily.get(5).get(FIELD), 1e-9, "a day against the day before");
    }

    @Test
    @DisplayName("it shows in the tooltip only, as a %, colored by its sign")
    void shownOnHoverOnly() throws IOException {
        for (Object[] chart : CHARTS) {
            JsonNode override = null;
            for (JsonNode o : panel((String) chart[0], (int) chart[1]).path("fieldConfig").path("overrides")) {
                if (o.path("matcher").path("options").asText().equals(FIELD)) {
                    override = o;
                }
            }
            assertNotNull(override, chart[0] + "");
            Map<String, JsonNode> properties = new LinkedHashMap<>();
            override.path("properties").forEach(p -> properties.put(p.path("id").asText(), p.path("value")));
            JsonNode hide = properties.get("custom.hideFrom");
            assertTrue(hide.path("legend").asBoolean(), chart[0] + ": not in the legend");
            assertFalse(hide.path("tooltip").asBoolean(), chart[0] + ": in the tooltip");
            assertEquals(0, properties.get("custom.lineWidth").asInt(), chart[0] + ": no line drawn");
            assertEquals("hidden", properties.get("custom.axisPlacement").asText(), chart[0] + ": no axis");
            assertEquals("percent", properties.get("unit").asText());
            assertEquals("thresholds", properties.get("color").path("mode").asText(),
                    chart[0] + ": the tooltip colors a value by its thresholds");
            JsonNode steps = properties.get("thresholds").path("steps");
            assertEquals("red", steps.get(0).path("color").asText());
            assertEquals("green", steps.get(steps.size() - 1).path("color").asText());
        }
    }

    private static JsonNode panel(String file, int id) throws IOException {
        for (JsonNode panel : JsonMapper.INSTANCE.readTree(Files.readString(DASHBOARDS.resolve(file))).path("panels")) {
            if (panel.path("id").asInt() == id) {
                return panel;
            }
        }
        throw new AssertionError(file + " has no panel " + id);
    }

    private List<Map<String, Double>> rows(String file, int id, String frame, LocalDate from) throws IOException {
        String sql = panel(file, id).path("targets").get(0).path("rawQueryText").asText()
                .replace("$symbol", "STOCK").replace("$frame", frame)
                .replace("${overlays:sqlstring}", "'EMA 10'").replace("${profile:sqlstring}", "'Main'")
                .replace("$__from/1000", String.valueOf(epoch(from) - 3600))
                .replace("$__to/1000", "4000000000");
        return database.read(connection -> {
            List<Map<String, Double>> rows = new ArrayList<>();
            try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
                ResultSetMetaData columns = rs.getMetaData();
                while (rs.next()) {
                    Map<String, Double> row = new LinkedHashMap<>();
                    for (int c = 1; c <= columns.getColumnCount(); c++) {
                        Object value = rs.getObject(c);
                        row.put(columns.getColumnLabel(c), value instanceof Number n ? n.doubleValue() : null);
                    }
                    rows.add(row);
                }
            }
            return rows;
        });
    }

    private static long epoch(LocalDate day) {
        return day.atTime(9, 15).atZone(ZoneId.of("Asia/Kolkata")).toEpochSecond();
    }
}
