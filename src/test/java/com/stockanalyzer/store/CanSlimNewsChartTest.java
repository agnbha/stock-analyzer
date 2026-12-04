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
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CAN SLIM's chart under the candles: a quarter's revenue and net profit on the day its results were filed (or, when no
 * filing is held, at the latest day the rules allow, drawn pale), and the company's announcements as lines.
 * All companies, figures and dates here are made up.
 */
class CanSlimNewsChartTest {

    private static final Path CANSLIM = Path.of("grafana", "dashboards", "06-canslim.json");
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int CHART = 23;
    private static final LocalDate FROM = LocalDate.of(2025, 12, 1);
    private static final LocalDate TO = LocalDate.of(2026, 11, 30);

    @TempDir
    Path directory;

    private Database database;

    @BeforeEach
    void setUp() {
        database = TestDatabase.open(directory);
        long acme = new com.stockanalyzer.store.jdbc.SqliteInstrumentRepository(database).findOrCreate("ACME", "NSE", "CASH");
        long other = new com.stockanalyzer.store.jdbc.SqliteInstrumentRepository(database).findOrCreate("OTHER", "NSE", "CASH");
        database.inTransaction(connection -> {
            try (PreparedStatement q = connection.prepareStatement(
                    "INSERT INTO company_quarter (instrument_id, period, sales, net_profit, eps) VALUES (?, ?, ?, ?, 1)")) {
                Object[][] quarters = {{acme, "2025-12", 100.0, 10.0}, {acme, "2026-03", 120.0, 12.0},
                        {acme, "2026-06", 130.0, -4.0}, {acme, "2026-09", 150.0, 18.0}, {other, "2026-09", 999.0, 99.0}};
                for (Object[] row : quarters) {
                    q.setLong(1, (Long) row[0]);
                    q.setString(2, (String) row[1]);
                    q.setDouble(3, (Double) row[2]);
                    q.setDouble(4, (Double) row[3]);
                    q.executeUpdate();
                }
            }
            try (PreparedStatement c = connection.prepareStatement("INSERT INTO company_announcement "
                    + "(instrument_id, position, announced_at, title, summary, url) VALUES (?, ?, ?, ?, ?, NULL)")) {
                Object[][] filings = {
                        // June's results, as screener.in lists them
                        {1, at(2026, 8, 6, 16), "Unaudited Financial Results For The Quarter Ended 30Th June, 2026",
                                "Acme Q1 results: revenue up."},
                        // a notice of September's meeting, two weeks before it: not the results
                        {2, at(2026, 10, 20, 11), "Board Meeting Intimation for To Consider And Approve The Financial "
                                + "Results For The Quarter Ended 30Th September, 2026", "Board meets on 4 Nov to approve results."},
                        // a call transcript after June's results: not the results either
                        {3, at(2026, 8, 12, 10), "Announcement under Regulation 30 (LODR)-Earnings Call Transcript",
                                "Transcript of the call on the financial results."},
                        // an old, unmarked filing from before NSE's feed was read
                        {4, at(2026, 7, 1, 12), "Announcement under Regulation 30 (LODR)-Credit Rating", "Rating reaffirmed."}};
                for (Object[] row : filings) {
                    c.setLong(1, acme);
                    c.setInt(2, (Integer) row[0]);
                    c.setLong(3, (Long) row[1]);
                    c.setString(4, (String) row[2]);
                    c.setString(5, (String) row[3]);
                    c.executeUpdate();
                }
            }
            try (PreparedStatement n = connection.prepareStatement("INSERT INTO nse_announcement (id, symbol, company, "
                    + "category, announced_at, text, file_url, marker, marker_reason, fetched_at) "
                    + "VALUES (?, ?, 'Acme Ltd', ?, ?, ?, NULL, ?, NULL, 0)")) {
                Object[][] filings = {
                        // September's results, on NSE's feed
                        {"n1", "ACME", "Outcome of Board Meeting", at(2026, 11, 4, 15),
                                "Acme Ltd has informed the Exchange that the Board approved the financial results.", 0},
                        {"n2", "ACME", "Bagging/Receiving of orders/contracts", at(2026, 11, 10, 12), "An order won.", 1},
                        {"n3", "ACME", "Action(s) taken or orders passed", at(2026, 11, 12, 18), "A tax demand.", -1},
                        {"n4", "OTHER", "Financial Result Updates", at(2026, 11, 1, 9), "Other's results.", 0}};
                for (Object[] row : filings) {
                    n.setString(1, (String) row[0]);
                    n.setString(2, (String) row[1]);
                    n.setString(3, (String) row[2]);
                    n.setLong(4, (Long) row[3]);
                    n.setString(5, (String) row[4]);
                    n.setInt(6, (Integer) row[5]);
                    n.executeUpdate();
                }
            }
            try (Statement s = connection.createStatement()) {
                s.executeUpdate("INSERT INTO nse_announcement_read (read_at, in_feed, kept, added, oldest_at, newest_at) "
                        + "VALUES (" + at(2026, 11, 1, 0) + ", 10, 4, 4, 0, 0)");
            }
        });
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    private static long at(int year, int month, int day, int hour) {
        return LocalDateTime.of(year, month, day, hour, 0).atZone(IST).toEpochSecond();
    }

    /** A day's bar is drawn where its candle is: 09:15 IST. */
    private static long candle(LocalDate day) {
        return day.atTime(LocalTime.of(9, 15)).atZone(IST).toEpochSecond();
    }

    @Test
    @DisplayName("a quarter's bars stand on the day its results were filed; with no filing held, pale at the deadline")
    void barsOnTheResultsDay() throws IOException {
        List<Map<String, Object>> rows = run(panel().path("targets").get(0).path("rawQueryText").asText(), "ACME");

        assertEquals(FROM.datesUntil(TO.plusDays(1)).count(), rows.size(), "a row a day, so a bar is a day wide");
        assertEquals(candle(FROM), ((Number) rows.getFirst().get("time")).longValue());
        Map<LocalDate, List<Object>> drawn = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            List<Object> values = new ArrayList<>(row.values()).subList(1, 5);
            if (values.stream().anyMatch(v -> v != null)) {
                LocalDate day = java.time.Instant.ofEpochSecond(((Number) row.get("time")).longValue()).atZone(IST)
                        .toLocalDate();
                drawn.put(day, values.stream().map(v -> v == null ? null : ((Number) v).doubleValue()).map(v -> (Object) v)
                        .toList());
            }
        }
        Map<LocalDate, List<Object>> wanted = new LinkedHashMap<>();
        wanted.put(LocalDate.of(2026, 2, 14), java.util.Arrays.asList(null, null, 100.0, 10.0)); // December: 45 days on
        wanted.put(LocalDate.of(2026, 5, 30), java.util.Arrays.asList(null, null, 120.0, 12.0)); // March: 60 days on
        wanted.put(LocalDate.of(2026, 8, 6), java.util.Arrays.asList(130.0, -4.0, null, null));  // June: screener.in's filing
        wanted.put(LocalDate.of(2026, 11, 4), java.util.Arrays.asList(150.0, 18.0, null, null)); // September: NSE's, not the notice
        assertEquals(wanted, drawn);
        assertEquals(List.of("time", "Revenue", "Net profit", "Revenue, date not known", "Net profit, date not known"),
                new ArrayList<>(rows.getFirst().keySet()));
    }

    @Test
    @DisplayName("lines for the announcements, by their mark, and one per quarter saying which it is; on this chart only")
    void announcementLines() throws IOException {
        Map<String, JsonNode> layers = new LinkedHashMap<>();
        for (JsonNode layer : dashboard().path("annotations").path("list")) {
            if (layer.has("filter")) {
                layers.put(layer.path("name").asText(), layer);
            }
        }
        assertEquals(List.of("Quarterly results", "Announcements: good news", "Announcements: bad news", "Announcements"),
                new ArrayList<>(layers.keySet()));
        for (JsonNode layer : layers.values()) {
            assertEquals(List.of(CHART), StreamSupport.stream(layer.path("filter").path("ids").spliterator(), false)
                    .map(JsonNode::asInt).toList(), "drawn on the new chart, not across the candles");
            assertFalse(layer.path("filter").path("exclude").asBoolean());
            assertEquals(layer.path("target").path("queryText").asText(), layer.path("target").path("rawQueryText").asText());
            assertEquals("time", layer.path("target").path("timeColumns").get(0).asText());
            assertTrue(layer.path("enable").asBoolean());
        }

        assertEquals(List.of("Bagging/Receiving of orders/contracts: An order won."),
                texts(layers.get("Announcements: good news")));
        assertEquals(List.of("Action(s) taken or orders passed: A tax demand."), texts(layers.get("Announcements: bad news")));
        List<String> grey = texts(layers.get("Announcements"));
        assertEquals(5, grey.size(), grey.toString());
        assertTrue(grey.contains("Announcement under Regulation 30 (LODR)-Credit Rating: Rating reaffirmed."),
                "screener.in's filings from before NSE's feed was read");
        assertTrue(grey.stream().noneMatch(t -> t.contains("Other's results")), "only the stock charted");
        assertTrue(grey.getLast().startsWith("Outcome of Board Meeting: "), grey.toString());

        List<String> quarters = texts(layers.get("Quarterly results"));
        assertEquals(List.of(
                "Dec 2025 quarter: revenue 100 crore, net profit 10 crore. The day it was reported is not known: drawn at "
                        + "the latest the rules allow, 45 days after the quarter.",
                "Mar 2026 quarter: revenue 120 crore, net profit 12 crore. The day it was reported is not known: drawn at "
                        + "the latest the rules allow, 60 days after the quarter.",
                "Jun 2026 quarter: revenue 130 crore, net profit -4 crore. Reported this day.",
                "Sep 2026 quarter: revenue 150 crore, net profit 18 crore. Reported this day."), quarters);
    }

    @Test
    @DisplayName("the chart sits under the buttons, across the page, its axes as wide as the candles' so the days line up")
    void underTheCandles() throws IOException {
        JsonNode chart = panel();
        JsonNode candles = panel(20);
        JsonNode buttons = panel(22);
        assertEquals("timeseries", chart.path("type").asText());
        assertEquals(buttons.path("gridPos").path("y").asInt() + buttons.path("gridPos").path("h").asInt(),
                chart.path("gridPos").path("y").asInt());
        assertEquals(0, chart.path("gridPos").path("x").asInt());
        assertEquals(24, chart.path("gridPos").path("w").asInt());
        assertEquals(candles.path("gridPos").path("w").asInt(), chart.path("gridPos").path("w").asInt());
        int width = chart.path("fieldConfig").path("defaults").path("custom").path("axisWidth").asInt();
        assertTrue(width > 0, "a fixed axis width");
        assertEquals(width, candles.path("fieldConfig").path("defaults").path("custom").path("axisWidth").asInt(),
                "both charts' axes the same width, so their plotting areas start and end together");
        assertEquals("bars", chart.path("fieldConfig").path("defaults").path("custom").path("drawStyle").asText());
        // A right axis on both: the candles' volume, the chart's net profit.
        assertTrue(dashboard().toString().contains("\"custom.axisPlacement\",\"value\":\"right\""));
        for (JsonNode panel : dashboard().path("panels")) {
            int y = panel.path("gridPos").path("y").asInt();
            if (panel.path("id").asInt() != CHART && y >= chart.path("gridPos").path("y").asInt()) {
                assertTrue(y >= chart.path("gridPos").path("y").asInt() + chart.path("gridPos").path("h").asInt(),
                        "panel " + panel.path("id") + " moved below the chart");
            }
        }
    }

    private List<String> texts(JsonNode layer) {
        return run(layer.path("target").path("rawQueryText").asText(), "ACME").stream()
                .map(row -> (String) row.get("text")).toList();
    }

    private List<Map<String, Object>> run(String sql, String symbol) {
        String executable = sql.replace("$symbol", symbol)
                .replace("$__from/1000", String.valueOf(FROM.atStartOfDay(IST).toEpochSecond()))
                .replace("$__to/1000", String.valueOf(TO.atTime(23, 59).atZone(IST).toEpochSecond()));
        assertFalse(executable.contains("$"), executable);
        return database.read(connection -> {
            List<Map<String, Object>> rows = new ArrayList<>();
            try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(executable)) {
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

    private static JsonNode dashboard() throws IOException {
        return JsonMapper.INSTANCE.readTree(Files.readString(CANSLIM));
    }

    private static JsonNode panel() throws IOException {
        return panel(CHART);
    }

    private static JsonNode panel(int id) throws IOException {
        return StreamSupport.stream(dashboard().path("panels").spliterator(), false)
                .filter(p -> p.path("id").asInt() == id).findFirst().orElseThrow();
    }
}
