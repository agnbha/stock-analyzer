package com.stockanalyzer.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.stockanalyzer.announcements.Announcement;
import com.stockanalyzer.announcements.AnnouncementMarker;
import com.stockanalyzer.canslim.CompanyProfile;
import com.stockanalyzer.store.AnnouncementRepository.Marked;
import com.stockanalyzer.store.jdbc.SqliteAnnouncementRepository;
import com.stockanalyzer.store.jdbc.SqliteCompanyProfileRepository;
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
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The Announcements page, by running its own queries over filings stored as the hourly run stores them. Made up. */
class AnnouncementsDashboardTest {

    private static final Path DASHBOARDS = Path.of("grafana", "dashboards");
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final LocalDate DAY = LocalDate.of(2026, 12, 2);
    /** All picked in a box: Grafana puts in the box's own All value as written (see {@link #picked}). */
    private static final String ALL = "<All>";
    private static final String ALL_SECTORS = "'Chemicals','Financial Services','Unclassified'";

    @TempDir
    Path directory;

    private Database database;

    @BeforeEach
    void setUp() {
        database = TestDatabase.open(directory);
        SqliteInstrumentRepository instruments = new SqliteInstrumentRepository(database);
        SqliteCompanyProfileRepository profiles = new SqliteCompanyProfileRepository(database);
        profiles.save(instruments.findOrCreate("ACME", "NSE", "CASH"), profile("Specialty Chemicals"), 1);
        profiles.save(instruments.findOrCreate("BOLT", "NSE", "CASH"), profile("Private Sector Bank"), 1);
        instruments.findOrCreate("DELTA", "NSE", "CASH");   // held, never read, nothing filed
        instruments.findOrCreate("EMBER", "BSE", "CASH");   // on BSE alone, so never in NSE's feed
        AnnouncementMarker marker = new AnnouncementMarker();
        List<Marked> filings = new ArrayList<>();
        for (Announcement a : List.of(
                filing("1", "ACME", DAY, 10, "Bagging/Receiving of orders/contracts",
                        "Acme Ltd won an order worth Rs 120 crore.", "https://archives.example/1.pdf"),
                filing("2", "BOLT", DAY, 23, "Action(s) taken or orders passed",
                        "Bolt Ltd received a GST demand with a penalty.", "https://archives.example/2.zip"),
                filing("3", "CRANE", DAY.minusDays(1), 12, "Spurt in Volume", null, null),
                filing("4", "ACME", DAY.minusDays(30), 9, "Press Release", "Old news.", null),
                filing("5", null, DAY, 11, "Trust Update", "A trust on neither of NSE's lists.", null))) {
            filings.add(new Marked(a, marker.mark(a.category(), a.text())));
        }
        new SqliteAnnouncementRepository(database).save(filings, 1);
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    private static CompanyProfile profile(String classification) {
        return new CompanyProfile(null, classification, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, List.of(), List.of(), List.of(), List.of());
    }

    /** A filing; with no line of NSE's given, the kind it writes when it says no more than the subject. */
    private static Announcement filing(String id, String symbol, LocalDate day, int hour, String category, String text,
                                       String url) {
        String company = symbol == null ? "Example Infra Trust" : symbol + " Ltd";
        return new Announcement(id, symbol, company, category,
                LocalDateTime.of(day, java.time.LocalTime.of(hour, 30)).atZone(IST).toEpochSecond(),
                text != null ? text : company + " has informed the Exchange about " + category, url);
    }

    @Test
    @DisplayName("the table: newest first, NSE's line, the mark, the sector, the document's link; no filing without a symbol")
    void table() throws IOException {
        List<Map<String, Object>> rows = rows(4, ALL_SECTORS, ALL, ALL, ALL);

        assertEquals(List.of("BOLT", "ACME", "CRANE"), column(rows, "Symbol"), "the last week, newest first");
        assertEquals(List.of("When", "Symbol", "Company", "Sector", "Subject", "Impact", "Summary", "Filing", "url",
                "Why marked"), new ArrayList<>(rows.getFirst().keySet()));
        assertEquals(List.of(-1, 1, 0), column(rows, "Impact").stream().map(v -> ((Number) v).intValue()).toList());
        assertEquals(List.of("Financial Services", "Chemicals", "Unclassified"), column(rows, "Sector"),
                "a company with no instrument held is Unclassified, never blank");
        assertEquals("CRANE Ltd has informed the Exchange about Spurt in Volume", rows.get(2).get("Summary"));
        assertEquals(List.of("File", "PDF", ""), column(rows, "Filing"));
        assertEquals("https://archives.example/1.pdf", rows.get(1).get("url"));
        assertEquals(LocalDateTime.of(DAY, java.time.LocalTime.of(23, 30)).atZone(IST).toEpochSecond() * 1000,
                ((Number) rows.getFirst().get("When")).longValue());
        assertTrue(rows.stream().allMatch(r -> r.get("Why marked") instanceof String));
    }

    @Test
    @DisplayName("each box narrows the list: sector, symbol, subject and impact; All is every one")
    void filters() throws IOException {
        assertEquals(List.of("ACME"), column(rows(4, "'Chemicals'", ALL, ALL, ALL), "Symbol"));
        assertEquals(List.of("CRANE"), column(rows(4, "'Unclassified'", ALL, ALL, ALL), "Symbol"));
        assertEquals(List.of("BOLT", "CRANE"), column(rows(4, ALL_SECTORS, "'BOLT','CRANE'", ALL, ALL), "Symbol"));
        assertEquals(List.of("CRANE"), column(rows(4, ALL_SECTORS, ALL, "'Spurt in Volume'", ALL), "Symbol"));
        assertEquals(List.of("BOLT"), column(rows(4, ALL_SECTORS, ALL, ALL, "'-1'"), "Symbol"));
        assertEquals(List.of("ACME", "CRANE"), column(rows(4, ALL_SECTORS, ALL, ALL, "'1','0'"), "Symbol"));
    }

    @Test
    @DisplayName("the counts and the bars a day, by the exchange's day: a filing at 23:30 IST is that day's")
    void countsAndDays() throws IOException {
        Map<String, Object> counts = rows(2, ALL_SECTORS, ALL, ALL, ALL).getFirst();
        assertEquals(List.of(3, 1, 1), List.of(((Number) counts.get("Announcements")).intValue(),
                ((Number) counts.get("Positive")).intValue(), ((Number) counts.get("Negative")).intValue()));

        List<Map<String, Object>> days = rows(3, ALL_SECTORS, ALL, ALL, ALL);
        assertEquals(List.of(DAY.minusDays(1).atStartOfDay(IST).toEpochSecond(), DAY.atStartOfDay(IST).toEpochSecond()),
                column(days, "time").stream().map(v -> ((Number) v).longValue()).toList());
        assertEquals(List.of(1, 1, 0), List.of(((Number) days.get(1).get("Positive")).intValue(),
                ((Number) days.get(1).get("Negative")).intValue(), ((Number) days.get(1).get("Neither")).intValue()));
    }

    @Test
    @DisplayName("the boxes: sectors with Unclassified last, symbols narrowed by the sectors, NSE's subjects")
    void boxes() throws IOException {
        Map<String, JsonNode> variables = new LinkedHashMap<>();
        dashboard("12-announcements.json").path("templating").path("list")
                .forEach(v -> variables.put(v.path("name").asText(), v));
        assertEquals(List.of("sector", "symbol", "category", "impact"), new ArrayList<>(variables.keySet()));
        for (String box : List.of("symbol", "category", "impact")) {
            assertEquals("'__all'", variables.get(box).path("allValue").asText(),
                    box + ": All is one word, not 2,000 names, and quoted, since Grafana puts it in as written");
        }
        assertEquals("Unclassified", select(variables.get("sector").path("query").asText()).getLast());
        assertEquals(List.of("ACME"), select(variables.get("symbol").path("query").asText()
                .replace("${sector:sqlstring}", "'Chemicals'")));
        assertEquals(List.of("ACME", "BOLT", "CRANE", "DELTA", "EMBER"), select(variables.get("symbol").path("query").asText()
                .replace("${sector:sqlstring}", ALL_SECTORS)),
                "every stock held, filed or not, and a company that filed without being held: Grafana drops a symbol a "
                        + "link brings that is not among the box's choices and shows All instead");
        assertEquals(4, select(variables.get("category").path("query").asText()).size());
        assertEquals("Positive : 1,Negative : -1,Neither : 0", variables.get("impact").path("query").asText());
    }

    @Test
    @DisplayName("CAN SLIM's header opens the page; Company Details and the button under CAN SLIM's chart open it on the company")
    void links() throws IOException {
        JsonNode canSlim = link(dashboard("06-canslim.json"), "Announcements");
        assertEquals("/d/stockanalyzer-announcements/announcements", canSlim.path("url").asText());
        assertTrue(!canSlim.path("keepTime").asBoolean(), "the page's own 3 months, not CAN SLIM's year");
        assertTrue(link(dashboard("07-company-details.json"), "Announcements").path("includeVars").asBoolean(),
                "carries the symbol picked");

        String buttons = StreamSupport.stream(dashboard("06-canslim.json").path("panels").spliterator(), false)
                .filter(p -> p.path("id").asInt() == 22).findFirst().orElseThrow().path("options").path("content").asText();
        assertTrue(buttons.contains("<a href=\"/d/stockanalyzer-announcements/announcements?${symbol:queryparam}\""),
                "the symbol on the chart, and no time range: the page's own 3 months");
        assertTrue(buttons.indexOf(">Company Details</a>") < buttons.indexOf(">Company Announcements</a>"), buttons);
    }

    @Test
    @DisplayName("a click on a count sets Impact to match, keeping the other boxes and the range")
    void countsSetTheImpactBox() throws IOException {
        JsonNode counts = StreamSupport.stream(dashboard("12-announcements.json").path("panels").spliterator(), false)
                .filter(p -> p.path("id").asInt() == 2).findFirst().orElseThrow();
        Map<String, String> wanted = Map.of("Announcements", "All", "Positive", "1", "Negative", "-1");
        Map<String, String> found = new LinkedHashMap<>();
        for (JsonNode override : counts.path("fieldConfig").path("overrides")) {
            for (JsonNode property : override.path("properties")) {
                if (!property.path("id").asText().equals("links")) {
                    continue;
                }
                assertEquals(1, property.path("value").size(), "one link, so a click follows it with no menu");
                String url = property.path("value").get(0).path("url").asText();
                assertTrue(url.startsWith("/d/stockanalyzer-announcements/announcements?"), url);
                for (String kept : List.of("${sector:queryparam}", "${symbol:queryparam}", "${category:queryparam}",
                        "${__url_time_range}")) {
                    assertTrue(url.contains("&" + kept), "keeps " + kept + ": " + url);
                }
                java.util.regex.Matcher impact = java.util.regex.Pattern.compile("&var-impact=([^&]+)").matcher(url);
                assertTrue(impact.find(), url);
                found.put(override.path("matcher").path("options").asText(), impact.group(1));
            }
        }
        assertEquals(wanted, found);
        // Positive and Negative pick the Impact box's own choices (All is Grafana's word for every one).
        String choices = StreamSupport.stream(dashboard("12-announcements.json").path("templating").path("list")
                .spliterator(), false).filter(v -> v.path("name").asText().equals("impact")).findFirst().orElseThrow()
                .path("query").asText();
        assertTrue(choices.contains("Positive : 1") && choices.contains("Negative : -1"), choices);
    }

    @Test
    @DisplayName("the header opens the market pages, each on its own range")
    void marketLinks() throws IOException {
        JsonNode page = dashboard("12-announcements.json");
        Map<String, String> pages = Map.of("Bonds and Commodities", "/d/stockanalyzer-markets/bonds-and-commodities",
                "Institutional Investment", "/d/stockanalyzer-institutional/institutional-investment",
                "Market Watch", "/d/stockanalyzer-marketwatch/market-watch");
        pages.forEach((title, url) -> {
            JsonNode link = link(page, title);
            assertEquals(url, link.path("url").asText());
            assertTrue(!link.path("keepTime").asBoolean(), title + ": its ranges start at 3 months, so not this page's week");
        });
    }

    @Test
    @DisplayName("Announcements opens on the last 3 months; it and CAN SLIM offer nothing shorter than 7 days")
    void timeRanges() throws IOException {
        JsonNode page = dashboard("12-announcements.json");
        assertEquals("now-3M", page.path("time").path("from").asText());
        assertEquals("now", page.path("time").path("to").asText());
        assertEquals(List.of("Last 7 days", "Last 30 days", "Last 3 months", "Last 6 months", "Last 1 year"), offered(page));
        assertEquals(List.of("Last 7 days", "Last 30 days", "Last 3 months", "Last 6 months", "Last 1 year", "Last 2 years"),
                offered(dashboard("06-canslim.json")));
        assertEquals("now-1y", dashboard("06-canslim.json").path("time").path("from").asText(), "CAN SLIM keeps its year");
    }

    private static List<String> offered(JsonNode dashboard) {
        List<String> offered = new ArrayList<>();
        for (JsonNode range : dashboard.path("timepicker").path("quick_ranges")) {
            assertEquals("now", range.path("to").asText());
            offered.add(range.path("display").asText());
        }
        return offered;
    }

    private static JsonNode link(JsonNode dashboard, String title) {
        return StreamSupport.stream(dashboard.path("links").spliterator(), false)
                .filter(l -> l.path("title").asText().equals(title)).findFirst().orElseThrow();
    }

    private static JsonNode dashboard(String file) throws IOException {
        return JsonMapper.INSTANCE.readTree(Files.readString(DASHBOARDS.resolve(file)));
    }

    private List<Map<String, Object>> rows(int panel, String sectors, String symbols, String categories, String impact)
            throws IOException {
        JsonNode found = StreamSupport.stream(dashboard("12-announcements.json").path("panels").spliterator(), false)
                .filter(p -> p.path("id").asInt() == panel).findFirst().orElseThrow();
        long to = DAY.plusDays(1).atStartOfDay(IST).toEpochSecond();
        long from = DAY.minusDays(7).atStartOfDay(IST).toEpochSecond();
        String sql = found.path("targets").get(0).path("rawQueryText").asText()
                .replace("$__from/1000", String.valueOf(from)).replace("$__to/1000", String.valueOf(to))
                .replace("${sector:sqlstring}", sectors).replace("${symbol:sqlstring}", picked("symbol", symbols))
                .replace("${category:sqlstring}", picked("category", categories))
                .replace("${impact:sqlstring}", picked("impact", impact));
        assertTrue(!sql.contains("$"), sql);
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

    /**
     * What Grafana puts in for a box: the values picked, quoted by :sqlstring, or with All picked the box's allValue
     * exactly as the dashboard writes it, since Grafana applies no format to a custom All value.
     */
    private static String picked(String box, String values) throws IOException {
        if (!ALL.equals(values)) {
            return values;
        }
        return StreamSupport.stream(dashboard("12-announcements.json").path("templating").path("list").spliterator(), false)
                .filter(v -> v.path("name").asText().equals(box)).findFirst().orElseThrow().path("allValue").asText();
    }

    private List<String> select(String sql) {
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

    private static List<Object> column(List<Map<String, Object>> rows, String name) {
        return rows.stream().map(r -> r.get(name)).toList();
    }
}
