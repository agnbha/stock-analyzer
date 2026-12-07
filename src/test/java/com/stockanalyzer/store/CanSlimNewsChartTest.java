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
            try (PreparedStatement n = connection.prepareStatement("INSERT INTO announcement (id, exchange, symbol, "
                    + "company, category, announced_at, text, file_url, marker, marker_reason, fetched_at) "
                    + "VALUES (?, 'NSE', ?, 'Acme Ltd', ?, ?, ?, NULL, ?, NULL, 0)")) {
                Object[][] filings = {
                        // September's results, on NSE's feed
                        {"n1", "ACME", "Outcome of Board Meeting", at(2026, 11, 4, 15),
                                "Acme Ltd has informed the Exchange that the Board approved the financial results.", 0},
                        {"n2", "ACME", "Bagging/Receiving of orders/contracts", at(2026, 11, 10, 12), "An order won from M&M <large>.", 1},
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
                s.executeUpdate("INSERT INTO announcement_read (exchange, read_at, in_feed, kept, added, oldest_at, newest_at) "
                        + "VALUES ('NSE', " + at(2026, 11, 1, 0) + ", 10, 4, 4, 0, 0)");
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
    @DisplayName("everything in a window of days is listed together on one bar, coloured by its worst news; on this chart only")
    void announcementWindows() throws IOException {
        Map<String, JsonNode> layers = layers();
        assertEquals(List.of("News: bad", "News: good", "Quarterly results", "Announcements"),
                new ArrayList<>(layers.keySet()));
        for (JsonNode layer : layers.values()) {
            assertEquals(List.of(CHART), StreamSupport.stream(layer.path("filter").path("ids").spliterator(), false)
                    .map(JsonNode::asInt).toList(), "drawn on the new chart, not across the candles");
            assertFalse(layer.path("filter").path("exclude").asBoolean());
            assertEquals(layer.path("target").path("queryText").asText(), layer.path("target").path("rawQueryText").asText());
            assertEquals(List.of("time", "timeEnd"), StreamSupport.stream(layer.path("target").path("timeColumns")
                    .spliterator(), false).map(JsonNode::asText).toList(), "a window, from time to timeEnd");
            assertTrue(layer.path("enable").asBoolean());
        }

        // A year shown: windows of six days, from midnight in India.
        List<Map<String, Object>> bad = run(sql(layers, "News: bad"), "ACME", FROM, TO);
        assertEquals(1, bad.size(), bad.toString());
        assertEquals(LocalDate.of(2026, 11, 9).atStartOfDay(IST).toEpochSecond(), ((Number) bad.getFirst().get("time")).longValue());
        assertEquals(LocalDate.of(2026, 11, 15).atStartOfDay(IST).toEpochSecond(),
                ((Number) bad.getFirst().get("timeEnd")).longValue());
        assertEquals(List.of("2 items", "10 Nov 12:00 Bagging/Receiving of orders/contracts: An order won from M&M <large>.",
                "12 Nov 18:00 Action(s) taken or orders passed: A tax demand."), lines(bad.getFirst()),
                "the good news and the bad in one window, in order: red, since one of them is bad");
        String html = (String) bad.getFirst().get("text");
        assertTrue(html.contains("M&amp;M &lt;large&gt;"), "NSE's line is text, never markup: " + html);
        assertTrue(html.indexOf("color: #3aa76d;") < html.indexOf("color: #e02f44;"), "a green dot, then a red one");

        assertEquals(List.of(), run(sql(layers, "News: good"), "ACME", FROM, TO), "the only good news shares a red window");

        List<List<String>> results = run(sql(layers, "Quarterly results"), "ACME", FROM, TO).stream().map(this::lines).toList();
        assertEquals(List.of(
                List.of("1 item", "14 Feb Results, Dec 2025 quarter: revenue 100 crore, net profit 10 crore. The day it was "
                        + "reported is not known: shown at the latest the rules allow, 45 days after the quarter."),
                List.of("1 item", "30 May Results, Mar 2026 quarter: revenue 120 crore, net profit 12 crore. The day it was "
                        + "reported is not known: shown at the latest the rules allow, 60 days after the quarter."),
                List.of("2 items", "6 Aug Results, Jun 2026 quarter: revenue 130 crore, net profit -4 crore. Reported this day.",
                        "6 Aug 16:00 Unaudited Financial Results For The Quarter Ended 30Th June, 2026: Acme Q1 results: revenue up."),
                List.of("2 items", "4 Nov Results, Sep 2026 quarter: revenue 150 crore, net profit 18 crore. Reported this day.",
                        "4 Nov 15:00 Outcome of Board Meeting: Acme Ltd has informed the Exchange that the Board approved the "
                                + "financial results.")), results);

        List<List<String>> other = run(sql(layers, "Announcements"), "ACME", FROM, TO).stream().map(this::lines).toList();
        assertEquals(List.of(
                List.of("1 item", "1 Jul 12:00 Announcement under Regulation 30 (LODR)-Credit Rating: Rating reaffirmed."),
                List.of("1 item", "12 Aug 10:00 Announcement under Regulation 30 (LODR)-Earnings Call Transcript: Transcript "
                        + "of the call on the financial results."),
                List.of("1 item", "20 Oct 11:00 Board Meeting Intimation for To Consider And Approve The Financial Results For "
                        + "The Quarter Ended 30Th September, 2026: Board meets on 4 Nov to approve results.")), other,
                "screener.in's filings from before NSE's feed was read, unmarked; never another company's");
    }

    @Test
    @DisplayName("BSE's copy of an NSE filing is not listed again in a window; a filing only BSE put out is")
    void bseFilings() throws IOException {
        database.inTransaction(connection -> {
            try (PreparedStatement b = connection.prepareStatement("INSERT INTO announcement (id, exchange, symbol, "
                    + "company, category, announced_at, text, file_url, marker, marker_reason, fetched_at, same_as) "
                    + "VALUES (?, 'BSE', 'ACME', 'Acme Ltd', ?, ?, ?, NULL, 0, NULL, 0, ?)")) {
                Object[][] filings = {
                        {"b1", "Updates", at(2026, 11, 10, 12) + 120, "Acme Ltd wins an order.", "n2"},
                        {"b2", "Disclosure under SEBI Takeover Regulations", at(2026, 11, 11, 11),
                                "A promoter bought shares.", null}};
                for (Object[] row : filings) {
                    b.setString(1, (String) row[0]);
                    b.setString(2, (String) row[1]);
                    b.setLong(3, (Long) row[2]);
                    b.setString(4, (String) row[3]);
                    b.setString(5, (String) row[4]);
                    b.executeUpdate();
                }
            }
        });
        List<Map<String, Object>> bad = run(sql(layers(), "News: bad"), "ACME", FROM, TO);
        assertEquals(List.of("3 items", "10 Nov 12:00 Bagging/Receiving of orders/contracts: An order won from M&M <large>.",
                "11 Nov 11:00 Disclosure under SEBI Takeover Regulations: A promoter bought shares.",
                "12 Nov 18:00 Action(s) taken or orders passed: A tax demand."), lines(bad.getFirst()));
    }

    @Test
    @DisplayName("a window is a day on a short range, and lists at most 15, saying how many more")
    void shortRangeAndBusyWindows() throws IOException {
        Map<String, JsonNode> layers = layers();
        database.inTransaction(connection -> {
            try (PreparedStatement n = connection.prepareStatement("INSERT INTO announcement (id, exchange, symbol, "
                    + "company, category, announced_at, text, file_url, marker, marker_reason, fetched_at) "
                    + "VALUES (?, 'NSE', 'BUSY', 'Busy Ltd', 'Updates', ?, 'Routine.', NULL, 0, NULL, 0)")) {
                for (int i = 0; i < 17; i++) {
                    n.setString(1, "busy" + i);
                    n.setLong(2, at(2026, 11, 25, 9) + i * 60L);
                    n.executeUpdate();
                }
            }
        });
        List<Map<String, Object>> week = run(sql(layers, "Announcements"), "BUSY", LocalDate.of(2026, 11, 23),
                LocalDate.of(2026, 11, 29));
        assertEquals(1, week.size());
        assertEquals(86400, ((Number) week.getFirst().get("timeEnd")).longValue() - ((Number) week.getFirst().get("time")).longValue(),
                "a day: on a week, a day is wide enough to point at");
        List<String> lines = lines(week.getFirst());
        assertEquals("17 items", lines.getFirst());
        assertEquals(17, lines.size(), "the count, 15 of them and a line for the rest");
        assertEquals("25 Nov 09:14 Updates: Routine.", lines.get(15));
        assertEquals("... and 2 more on the Announcements page", lines.getLast());
    }

    private Map<String, JsonNode> layers() throws IOException {
        Map<String, JsonNode> layers = new LinkedHashMap<>();
        for (JsonNode layer : dashboard().path("annotations").path("list")) {
            if (layer.has("filter")) {
                layers.put(layer.path("name").asText(), layer);
            }
        }
        return layers;
    }

    private static String sql(Map<String, JsonNode> layers, String name) {
        return layers.get(name).path("target").path("rawQueryText").asText();
    }

    /** A window's tooltip as its lines of text: what the reader sees, with the markup and the dots taken out. */
    private List<String> lines(Map<String, Object> window) {
        String html = (String) window.get("text");
        List<String> lines = new ArrayList<>();
        for (String block : html.split("</div>")) {
            String text = block.replaceAll("<[^>]+>", "").replace("&#9679;", "").replace("&amp;", "&")
                    .replace("&lt;", "<").replace("&gt;", ">").trim();
            if (!text.isEmpty()) {
                lines.add(text);
            }
        }
        return lines;
    }

    @Test
    @DisplayName("the buy signals and the strong charts the rules do not flag stand side by side, the same height")
    void listsSideBySide() throws IOException {
        JsonNode buys = panel(10).path("gridPos");
        JsonNode strong = panel(12).path("gridPos");
        assertEquals(List.of(0, 12, 12, 12), List.of(buys.path("x").asInt(), buys.path("w").asInt(),
                strong.path("x").asInt(), strong.path("w").asInt()));
        assertEquals(buys.path("y").asInt(), strong.path("y").asInt());
        assertEquals(buys.path("h").asInt(), strong.path("h").asInt());
        assertEquals(buys.path("y").asInt() + buys.path("h").asInt(), panel(11).path("gridPos").path("y").asInt(),
                "the sell signals straight under them");
        List<JsonNode> panels = new ArrayList<>();
        dashboard().path("panels").forEach(panels::add);
        for (int a = 0; a < panels.size(); a++) {
            for (int b = a + 1; b < panels.size(); b++) {
                JsonNode p = panels.get(a).path("gridPos");
                JsonNode q = panels.get(b).path("gridPos");
                assertTrue(p.path("x").asInt() + p.path("w").asInt() <= q.path("x").asInt()
                        || q.path("x").asInt() + q.path("w").asInt() <= p.path("x").asInt()
                        || p.path("y").asInt() + p.path("h").asInt() <= q.path("y").asInt()
                        || q.path("y").asInt() + q.path("h").asInt() <= p.path("y").asInt(),
                        "panels " + panels.get(a).path("id") + " and " + panels.get(b).path("id") + " overlap");
            }
        }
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

    private List<Map<String, Object>> run(String sql, String symbol) {
        return run(sql, symbol, FROM, TO);
    }

    private List<Map<String, Object>> run(String sql, String symbol, LocalDate from, LocalDate to) {
        String executable = sql.replace("$symbol", symbol)
                .replace("$__from/1000", String.valueOf(from.atStartOfDay(IST).toEpochSecond()))
                .replace("$__to/1000", String.valueOf(to.atTime(23, 59).atZone(IST).toEpochSecond()));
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
