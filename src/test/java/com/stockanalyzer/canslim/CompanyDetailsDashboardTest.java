package com.stockanalyzer.canslim;

import com.fasterxml.jackson.databind.JsonNode;
import com.stockanalyzer.store.CompanyProfileRepository;
import com.stockanalyzer.store.Database;
import com.stockanalyzer.store.TestDatabase;
import com.stockanalyzer.store.jdbc.SqliteCompanyProfileRepository;
import com.stockanalyzer.store.jdbc.SqliteInstrumentRepository;
import com.stockanalyzer.util.JsonMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Company Details page: everything read from a company's screener.in page, for one symbol at a time. Each check
 * runs a panel's own query over profiles saved the way {@code CanSlimMain profiles} saves them.
 *
 * <p>The expected figures for WELSPUNLIV come from its quarterly table as the page prints it (Sep 2026: sales 2,838,
 * net profit 170, EPS 1.79; Sep 2025: 2,441, 15, 0.14; Jun 2026: 2,795, 163) and its shareholding (Sep 2026:
 * promoters 63.77, FII 9.07, DII 12.09, public 14.71, 203,526 holders; Jun 2026: 66.36, 5.21, 11.38, 16.69, 223,860;
 * Sep 2025: 66.24, 4.97, 8.58, 19.84, 273,918).
 */
class CompanyDetailsDashboardTest {

    private static final long NOW = 1_793_000_000L;
    private static final Path DASHBOARD = Path.of("grafana", "dashboards", "07-company-details.json");

    @TempDir
    Path directory;

    private Database database;
    private CompanyProfileRepository profiles;
    private SqliteInstrumentRepository instruments;
    private CompanyProfile welspun;

    @BeforeEach
    void setUp() throws IOException {
        database = TestDatabase.open(directory);
        profiles = new SqliteCompanyProfileRepository(database);
        instruments = new SqliteInstrumentRepository(database);
        try (InputStream in = getClass().getResourceAsStream("/screener/company-welspunliv.html")) {
            welspun = ScreenerCompanyParser.profile(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    @Test
    @DisplayName("the tiles show the company at the latest price, and its latest quarter against the same one a year earlier")
    void tiles() throws IOException {
        profiles.save(id("WELSPUNLIV"), welspun, NOW);

        Map<String, Object> about = only(panel(1, "WELSPUNLIV"));
        assertEquals(List.of("Sector", "About", "Read on"), List.copyOf(about.keySet()),
                "the quarters each section shows are in its own table");
        assertTrue(((String) about.get("About")).startsWith("Welspun Living Limited"));

        Map<String, Object> valuation = only(panel(2, "WELSPUNLIV"));
        assertEquals(14, valuation.size(), "one tile per figure");
        assertEquals(254.0, number(valuation, "Price"), 1e-9, "with no price of our own, the page's");
        assertEquals(23_968.0, number(valuation, "Mkt cap (₹ Cr)"), 0.5);
        assertEquals(55.6, number(valuation, "P/E"), 1e-9, "254 / 4.57, to one decimal");

        Map<String, Object> growth = only(panel(3, "WELSPUNLIV"));
        assertEquals(24.0, number(growth, "Profit growth (TTM)"), 1e-9, "as screener.in prints it");
        assertEquals(16.3, number(growth, "Quarter revenue, YoY"), 1e-9, "2,838 against 2,441");
        assertEquals(1033.3, number(growth, "Quarter profit, YoY"), 1e-9, "170 against 15");
        assertEquals(6.0, number(growth, "Quarter net margin"), 1e-9, "170 of 2,838");
    }

    @Test
    @DisplayName("each quarter is set against the same quarter a year earlier and the one before it, newest first")
    void quarterlyTable() throws IOException {
        profiles.save(id("WELSPUNLIV"), welspun, NOW);

        List<Map<String, Object>> rows = panel(7, "WELSPUNLIV");
        assertEquals(8, rows.size());
        assertEquals("Sep 2026", rows.getFirst().get("Quarter"));
        assertEquals("Dec 2024", rows.getLast().get("Quarter"));

        Map<String, Object> latest = rows.getFirst();
        assertEquals(5.99, number(latest, "Net margin"), 1e-9);
        assertEquals(16.26, number(latest, "Revenue YoY"), 1e-9);
        assertEquals(1033.33, number(latest, "Profit YoY"), 1e-9);
        assertEquals(1178.57, number(latest, "EPS YoY"), 1e-9, "1.79 against 0.14");
        assertEquals(1.54, number(latest, "Revenue QoQ"), 1e-9, "2,838 against 2,795");
        assertEquals(4.29, number(latest, "Profit QoQ"), 1e-9, "170 against 163");

        Map<String, Object> dec2025 = rows.get(3);
        assertEquals("Dec 2025", dec2025.get("Quarter"));
        assertEquals(-100.0, number(dec2025, "EPS YoY"), 1e-9, "0.00 against 1.26: a fall to nothing is -100%");

        for (Map<String, Object> early : rows.subList(4, 8)) {
            assertNull(early.get("Revenue YoY"), early.get("Quarter") + " has no year-earlier quarter among the eight");
        }
        assertNull(rows.getLast().get("Revenue QoQ"), "nor the oldest a quarter before it");

        List<Map<String, Object>> bars = panel(4, "WELSPUNLIV");
        assertEquals("Dec 2024", bars.getFirst().get("Quarter"), "the charts run oldest to newest");
        assertEquals(8, panel(5, "WELSPUNLIV").size());
        assertEquals(5.99, number(panel(6, "WELSPUNLIV").getLast(), "Net margin"), 1e-9);
    }

    @Test
    @DisplayName("a change against a loss, or against a quarter that was not read, is blank rather than paired with the wrong quarter")
    void changesNeedAComparableQuarter() throws IOException {
        // No Sep 2025: the company's page skipped it, or it fell outside the quarters read.
        profiles.save(id("TURN"), company("Industrials › Construction › Civil Construction", 1_000.0, List.of(
                quarter("2025-03", 100, -10, -1.0),
                quarter("2025-06", 110, 5, 0.5),
                quarter("2025-12", 120, 6, 0.6),
                quarter("2026-03", 130, 13, 1.3),
                quarter("2026-06", 140, 14, 1.4))), NOW);

        Map<String, Map<String, Object>> byQuarter = new LinkedHashMap<>();
        panel(7, "TURN").forEach(row -> byQuarter.put((String) row.get("Quarter"), row));

        Map<String, Object> mar2026 = byQuarter.get("Mar 2026");
        assertEquals(30.0, number(mar2026, "Revenue YoY"), 1e-9, "130 against 100");
        assertNull(mar2026.get("Profit YoY"), "a year earlier it lost money: no percentage of a loss");
        assertNull(mar2026.get("EPS YoY"));
        assertEquals(8.33, number(mar2026, "Revenue QoQ"), 1e-9, "130 against Dec 2025's 120");

        assertEquals(180.0, number(byQuarter.get("Jun 2026"), "Profit YoY"), 1e-9, "14 against 5");
        Map<String, Object> dec2025 = byQuarter.get("Dec 2025");
        assertNull(dec2025.get("Revenue QoQ"), "Sep 2025 is missing; Jun 2025 is not the quarter before");
        assertNull(dec2025.get("Profit QoQ"));
        assertEquals(-10.0, number(byQuarter.get("Mar 2025"), "Net margin"), 1e-9, "a loss is a negative margin");

        Map<String, Object> growth = only(panel(3, "TURN"));
        assertEquals(27.3, number(growth, "Quarter revenue, YoY"), 1e-9, "the latest quarter, Jun 2026: 140 against 110");
        assertEquals(180.0, number(growth, "Quarter profit, YoY"), 1e-9);
    }

    @Test
    @DisplayName("holdings change in percentage points over the quarter and the year; the bars add up to the whole")
    void shareholding() throws IOException {
        profiles.save(id("WELSPUNLIV"), welspun, NOW);

        Map<String, Object> quarter = only(panel(10, "WELSPUNLIV"));
        assertEquals("Jun 2026", quarter.get("Since"));
        assertEquals(-2.59, number(quarter, "Promoters"), 1e-9, "63.77 from 66.36");
        assertEquals(3.86, number(quarter, "FII"), 1e-9);
        assertEquals(0.71, number(quarter, "DII"), 1e-9);
        assertEquals(-1.98, number(quarter, "Public"), 1e-9);
        assertEquals(-9.1, number(quarter, "Shareholders"), 1e-9, "203,526 from 223,860, in percent");

        Map<String, Object> year = only(panel(11, "WELSPUNLIV"));
        assertEquals("Sep 2025", year.get("Since"));
        assertEquals(-2.47, number(year, "Promoters"), 1e-9, "63.77 from Sep 2025's 66.24");
        assertEquals(4.10, number(year, "FII"), 1e-9);
        assertEquals(3.51, number(year, "DII"), 1e-9);
        assertEquals(-5.13, number(year, "Public"), 1e-9);
        assertEquals(-25.7, number(year, "Shareholders"), 1e-9, "203,526 from 273,918");

        Map<String, Object> latest = panel(8, "WELSPUNLIV").getLast();
        double whole = 0;
        for (String part : new String[]{"Promoters", "FII", "DII", "Public", "Government and others"}) {
            whole += number(latest, part);
        }
        assertEquals(100.0, whole, 0.02, "with government and others in, a bar is the whole company");
        assertEquals(203_526.0, number(panel(9, "WELSPUNLIV").getLast(), "Shareholders"), 1e-9);
        List<Map<String, Object>> table = panel(12, "WELSPUNLIV");
        assertEquals(8, table.size());
        assertEquals("Sep 2026", table.getFirst().get("Quarter"), "newest first");
    }

    @Test
    @DisplayName("a pattern filed between quarter-ends is compared with the quarter-end a quarter and a year back, named in Since")
    void holdingChangesFromAPatternFiledBetweenQuarterEnds() throws IOException {
        // A share issue in October: the company files an extra pattern for Oct 2026 after its Sep 2026 one.
        profiles.save(id("ISSUE"), holdings(
                holding("2025-06", 61.00, 2.00, 6.00, 31.00, 10_000),
                holding("2025-09", 61.00, 2.20, 6.30, 30.50, 10_400),
                holding("2026-03", 60.90, 2.50, 6.80, 29.80, 11_000),
                holding("2026-06", 60.90, 2.60, 7.00, 29.50, 12_000),
                holding("2026-09", 60.80, 2.90, 7.20, 29.10, 12_500),
                holding("2026-10", 57.80, 6.40, 7.60, 28.20, 12_600)), NOW);

        Map<String, Object> quarter = only(panel(10, "ISSUE"));
        assertEquals("Jun 2026", quarter.get("Since"), "Jul 2026 was not filed; Sep 2026 is a month back, not a quarter");
        assertEquals(-3.10, number(quarter, "Promoters"), 1e-9, "57.80 from 60.90");
        assertEquals(3.80, number(quarter, "FII"), 1e-9);
        assertEquals(5.0, number(quarter, "Shareholders"), 1e-9, "12,600 from 12,000");

        Map<String, Object> year = only(panel(11, "ISSUE"));
        assertEquals("Sep 2025", year.get("Since"), "Oct 2025 was not filed");
        assertEquals(-3.20, number(year, "Promoters"), 1e-9, "57.80 from 61.00");
        assertEquals(4.20, number(year, "FII"), 1e-9);

        // Every half year only: nothing a quarter back, so the quarter stays blank rather than spanning six months.
        profiles.save(id("HALF"), holdings(
                holding("2025-09", 70.00, 0.00, 0.00, 30.00, 900),
                holding("2026-03", 70.00, 0.00, 0.00, 30.00, 950),
                holding("2026-09", 69.00, 0.50, 0.00, 30.50, 1_000)), NOW);
        Map<String, Object> half = only(panel(10, "HALF"));
        assertNull(half.get("Since"));
        assertNull(half.get("Promoters"));
        assertEquals("Sep 2025", only(panel(11, "HALF")).get("Since"));
    }

    @Test
    @DisplayName("the comparison lists the symbol, then its industry, then its sector, each largest first, and skips pages with no figures")
    void comparison() throws IOException {
        profiles.save(id("WELSPUNLIV"), welspun, NOW);
        profiles.save(id("SMALLTEX"), company("Consumer Discretionary › Textiles › Textiles & Apparels › Garments & Apparels", 3_000.0, List.of()), NOW);
        profiles.save(id("BIGTEX"), company("Consumer Discretionary › Textiles › Textiles & Apparels › Garments & Apparels", 30_000.0, List.of()), NOW);
        profiles.save(id("CARS"), company("Consumer Discretionary › Automobile and Auto Components › Automobiles › 2/3 Wheelers", 9_000.0, List.of()), NOW);
        profiles.save(id("BANK"), company("Financial Services › Banks › Private Sector Bank", 900_000.0, List.of()), NOW);
        profiles.save(id("FMCG"), company("Fast Moving Consumer Goods › Diversified FMCG", 500_000.0, List.of()), NOW);
        profiles.saveEmpty(id("NIFTYBEES"), NOW);

        List<Map<String, Object>> rows = panel(13, "WELSPUNLIV");
        List<String> order = rows.stream().map(r -> (String) r.get("Symbol")).toList();
        assertEquals(List.of("WELSPUNLIV", "BIGTEX", "SMALLTEX", "CARS", "BANK", "FMCG"), order,
                "the symbol, its industry group by size, its sector, then the rest by size; no ETF");
        List<Object> peers = rows.stream().map(r -> r.get("Peer")).toList();
        assertEquals(Arrays.asList("selected", "same industry", "same industry", "same sector", null, null), peers);

        assertEquals("Other Textile Products", rows.getFirst().get("Industry"), "the last level of the classification");
        assertEquals("Diversified FMCG", rows.getLast().get("Industry"), "however many levels it has");
        assertEquals(16.3, number(rows.getFirst(), "Rev YoY"), 1e-9, "the same latest-quarter figures as the tiles");
        assertEquals(63.77, number(rows.getFirst(), "Promoters"), 1e-9, "the latest shareholding");

        List<String> fromABank = panel(13, "BANK").stream().map(r -> (String) r.get("Symbol")).toList();
        assertEquals("BANK", fromABank.getFirst(), "whichever symbol is picked comes first");
        assertEquals(6, fromABank.size());
    }

    @Test
    @DisplayName("an ETF is listed with a word on why its page is empty; a symbol never read is not listed")
    void anEtfAndAnUnreadSymbol() throws IOException {
        profiles.saveEmpty(id("NIFTYBEES"), NOW);
        id("NEVERREAD");

        String symbolQuery = symbolQuery();
        List<String> symbols = database.read(connection -> {
            List<String> listed = new ArrayList<>();
            try (var statement = connection.createStatement(); ResultSet rs = statement.executeQuery(symbolQuery)) {
                while (rs.next()) {
                    listed.add(rs.getString(1));
                }
            }
            return listed;
        });
        assertEquals(List.of("NIFTYBEES"), symbols);

        assertTrue(((String) only(panel(1, "NIFTYBEES")).get("About")).contains("no company figures"));
        for (int id : new int[]{4, 5, 6, 7, 8, 9, 10, 11, 12}) {
            assertTrue(panel(id, "NIFTYBEES").isEmpty(), "panel " + id);
        }
        assertTrue(panel(13, "NIFTYBEES").isEmpty(), "and the comparison has nothing to list");
    }

    @Test
    @DisplayName("the latest filings, newest first, with the time they were filed in IST, screener.in's line and a link")
    void announcements() throws IOException {
        profiles.save(id("EXAMPLE"), withDocuments(), NOW);

        List<Map<String, Object>> filings = panel(14, "EXAMPLE");
        assertEquals(5, filings.size());
        Map<String, Object> first = filings.getFirst();
        assertEquals("13 Nov 2026, 15:16", first.get("Filed"));
        assertEquals("Announcement under Regulation 30 (LODR)-Change in Management", first.get("Announcement"));
        assertEquals("Chief Financial Officer resigns; the board names the Company's treasurer as interim CFO.",
                first.get("What it says"));
        assertEquals("https://www.bseindia.com/stockinfo/AnnPdfOpen.aspx?Pname=aaaa1111.pdf", first.get("url"));
        assertEquals("", filings.get(1).get("What it says"), "a routine filing: empty, not null");
        assertEquals("4 Nov 2026, 12:21", filings.get(1).get("Filed"), "no leading zero on the day");
        assertEquals("27 Oct 2026, 18:24", filings.getLast().get("Filed"));
        assertEquals("PDF", first.get("Filing"), "the document filed, in a column of its own");
    }

    @Test
    @DisplayName("a filing screener.in links on its own site opens there, not on Grafana")
    void screenersOwnLinks() throws IOException {
        java.time.Instant at = java.time.Instant.ofEpochSecond(NOW - 86_400);
        profiles.save(id("EXAMPLE"), new CompanyProfile("A company.", null, 100.0, 10.0, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, List.of(), List.of(), List.of(
                        new CompanyProfile.Announcement(at, "Shareholding pattern", null, "/company/id/1/"),
                        new CompanyProfile.Announcement(at.minusSeconds(60), "Press release", null, null)),
                List.of()), NOW);

        List<Map<String, Object>> rows = panel(14, "EXAMPLE");
        assertEquals("https://www.screener.in/company/id/1/", rows.getFirst().get("url"));
        assertEquals("File", rows.getFirst().get("Filing"));
        assertEquals("", rows.getLast().get("url"));
        assertEquals("", rows.getLast().get("Filing"), "no link, nothing to click");
    }

    @Test
    @DisplayName("the exchanges' filings come first, marked and named by exchange; screener.in's fill in only what they lack")
    void exchangeFilingsBeforeScreeners() throws IOException {
        profiles.save(id("EXAMPLE"), withDocuments(), NOW);
        java.time.ZoneId ist = java.time.ZoneId.of("Asia/Kolkata");
        java.util.function.BiFunction<java.time.LocalDateTime, String[], com.stockanalyzer.announcements.Announcement> filing =
                (when, parts) -> new com.stockanalyzer.announcements.Announcement(parts[0], parts[1], "EXAMPLE",
                        "Example Ltd", parts[2], when.atZone(ist).toEpochSecond(), parts[3], parts[4]);
        com.stockanalyzer.announcements.AnnouncementMarker marker = new com.stockanalyzer.announcements.AnnouncementMarker();
        List<com.stockanalyzer.store.AnnouncementRepository.Marked> filings = new ArrayList<>();
        for (com.stockanalyzer.announcements.Announcement a : List.of(
                // a new one, after everything screener.in lists
                filing.apply(java.time.LocalDateTime.of(2026, 11, 20, 10, 30), new String[] {"x1", "NSE",
                        "Bagging/Receiving of orders/contracts", "Example Ltd won an order worth Rs 120 crore.",
                        "https://archives.example/x1.pdf"}),
                // the same filing as screener.in's newest (13 Nov, 15:16 IST), a few minutes apart
                filing.apply(java.time.LocalDateTime.of(2026, 11, 13, 15, 20), new String[] {"x2", "NSE",
                        "Change in Management", "Chief Financial Officer resigns.", "https://archives.example/x2.xml"}),
                // BSE's own
                filing.apply(java.time.LocalDateTime.of(2026, 11, 12, 9, 10), new String[] {"x3", "BSE", "Press Release",
                        "Example Ltd issued a press release.", null}))) {
            filings.add(new com.stockanalyzer.store.AnnouncementRepository.Marked(a, marker.mark(a.category(), a.text())));
        }
        new com.stockanalyzer.store.jdbc.SqliteAnnouncementRepository(database).save(filings, 1);

        List<Map<String, Object>> rows = panel(14, "EXAMPLE");
        assertEquals(List.of("NSE", "NSE", "BSE", "screener.in", "screener.in", "screener.in", "screener.in"),
                rows.stream().map(r -> r.get("Source")).toList(), "the exchanges' first (newest), screener.in's older ones after");
        assertEquals("20 Nov 2026, 10:30", rows.getFirst().get("Filed"));
        assertEquals("Bagging/Receiving of orders/contracts", rows.getFirst().get("Announcement"));
        assertEquals("Example Ltd won an order worth Rs 120 crore.", rows.getFirst().get("What it says"));
        assertEquals("https://archives.example/x1.pdf", rows.getFirst().get("url"));
        assertEquals(List.of("PDF", "File", "", "PDF"), rows.subList(0, 4).stream().map(r -> r.get("Filing")).toList(),
                "as on the Announcements page: a PDF, another kind of file (an XBRL page), and none to open");
        assertEquals(1L, ((Number) rows.getFirst().get("Impact")).longValue(), "marked as on the Announcements page");
        assertEquals("13 Nov 2026, 15:20", rows.get(1).get("Filed"));
        assertEquals("", rows.get(2).get("url"), "text columns are never null");
        assertEquals(0L, ((Number) rows.getLast().get("Impact")).longValue(), "screener.in's rows carry no mark");
        assertTrue(rows.stream().noneMatch(r -> "Announcement under Regulation 30 (LODR)-Change in Management"
                .equals(r.get("Announcement")) && "screener.in".equals(r.get("Source"))),
                "screener.in's copy of the 13 Nov filing is left out");
        assertEquals("27 Oct 2026, 18:24", rows.getLast().get("Filed"));
    }

    @Test
    @DisplayName("the latest calls, newest first, naming only the links the page gave")
    void concalls() throws IOException {
        profiles.save(id("EXAMPLE"), withDocuments(), NOW);

        List<Map<String, Object>> calls = panel(15, "EXAMPLE");
        assertEquals(8, calls.size());
        Map<String, Object> latest = calls.getFirst();
        assertEquals("Oct 2026", latest.get("Call"));
        assertEquals("Presentation", latest.get("Presentation"));
        assertEquals("Recording", latest.get("Recording"));
        assertNull(latest.get("Transcript"), "signed out, the page does not link it");
        assertEquals("https://www.bseindia.com/stockinfo/AnnPdfOpen.aspx?Pname=ppt-oct-2026.pdf",
                latest.get("presentation_url"));
        assertNull(calls.get(2).get("Presentation"), "May 2026 had none");
        assertEquals("Jan 2025", calls.getLast().get("Call"));
    }

    @Test
    @DisplayName("a page read again replaces the filings and calls; a page with nothing on it leaves none behind")
    void documentsAreReplacedOnEachRead() throws IOException {
        long example = id("EXAMPLE");
        profiles.save(example, withDocuments(), NOW - 86_400L);
        profiles.save(example, welspun, NOW);
        assertTrue(panel(14, "EXAMPLE").isEmpty(), "the page read today listed none");
        assertTrue(panel(15, "EXAMPLE").isEmpty());

        profiles.save(example, withDocuments(), NOW);
        profiles.saveEmpty(example, NOW);
        assertTrue(panel(14, "EXAMPLE").isEmpty());
        assertTrue(panel(15, "EXAMPLE").isEmpty());
    }

    @Test
    @DisplayName("each linked column opens the URL its query returns, and the URL columns themselves are hidden")
    void linksPointAtHiddenColumns() throws IOException {
        profiles.save(id("EXAMPLE"), withDocuments(), NOW);
        Pattern field = Pattern.compile("^\\$\\{__data\\.fields\\.(\\w+)}$");
        int links = 0;
        for (int id : new int[]{14, 15}) {
            JsonNode panel = StreamSupport.stream(dashboard().path("panels").spliterator(), false)
                    .filter(p -> p.path("id").asInt() == id).findFirst().orElseThrow();
            Set<String> columns = panel(id, "EXAMPLE").getFirst().keySet();
            Set<String> hidden = new HashSet<>();
            Map<String, String> linked = new LinkedHashMap<>();
            for (JsonNode override : panel.path("fieldConfig").path("overrides")) {
                String name = override.path("matcher").path("options").asText();
                for (JsonNode property : override.path("properties")) {
                    if (property.path("id").asText().equals("custom.hidden") && property.path("value").asBoolean()) {
                        hidden.add(name);
                    }
                    if (property.path("id").asText().equals("links")) {
                        Matcher url = field.matcher(property.path("value").get(0).path("url").asText());
                        assertTrue(url.matches(), name + ": " + property);
                        assertTrue(property.path("value").get(0).path("targetBlank").asBoolean(), name);
                        linked.put(name, url.group(1));
                    }
                }
            }
            for (Map.Entry<String, String> link : linked.entrySet()) {
                assertTrue(columns.contains(link.getKey()), id + ": no column " + link.getKey());
                assertTrue(columns.contains(link.getValue()), id + ": no column " + link.getValue());
                assertTrue(hidden.contains(link.getValue()), id + ": " + link.getValue() + " shows as a column");
                links++;
            }
            for (String column : columns) {
                assertTrue(!column.endsWith("url") || hidden.contains(column), id + ": " + column + " is not hidden");
            }
        }
        assertEquals(5, links, "the filing from its subject and its Filing column, and a call's presentation, transcript "
                + "and recording");
    }

    @Test
    @DisplayName("the latest call's summary, a heading or point a line, under a line naming the call; until one is read, how to read one")
    void concallSummary() throws IOException {
        long example = id("EXAMPLE");
        List<Map<String, Object>> none = panel(16, "EXAMPLE");
        assertEquals(1, none.size());
        assertTrue(((String) none.getFirst().get("Summary")).endsWith("read on request: Fetch concall summary, below."),
                "points at the button that shows the command: " + none);

        com.stockanalyzer.store.jdbc.SqliteConcallSummaryRepository summaries =
                new com.stockanalyzer.store.jdbc.SqliteConcallSummaryRepository(database);
        summaries.save(example, YearMonth.of(2026, 4), "/concalls/summary/4/",
                List.of(new ConcallSummary.Line(0, "Older call")), NOW);
        summaries.save(example, YearMonth.of(2026, 7), "/concalls/summary/7/", List.of(
                new ConcallSummary.Line(0, "Key takeaways"),
                new ConcallSummary.Line(1, "Two new customers in exports:"),
                new ConcallSummary.Line(2, "A five-year supply contract.")), NOW);

        List<Map<String, Object>> rows = panel(16, "EXAMPLE");
        assertEquals(List.of(
                "The Jul 2026 call, as summarised by screener.in (read 2026-10-26)",
                "\u258d KEY TAKEAWAYS",
                "\u2022 Two new customers in exports:",
                "\u2003\u2003\u25e6 A five-year supply contract."),
                rows.stream().map(row -> row.get("Summary")).toList(), "the latest call held, not April's");
    }

    @Test
    @DisplayName("a wrapped-text table never returns a null cell, which Grafana's table cannot measure")
    void wrappedTablesHaveNoNullCells() throws IOException {
        // Grafana 11.6 sizes a table whose cells wrap by reading the length of the first row's value in every text
        // column, and fails the whole panel ("An unexpected error happened") when one is null: a routine filing with no
        // one-liner at the top of the announcements did it.
        profiles.save(id("EXAMPLE"), withDocuments(), NOW);
        profiles.saveEmpty(id("NIFTYBEES"), NOW);
        profiles.save(id("NOSECTOR"), company(null, 1_000.0, List.of()), NOW);
        int checked = 0;
        for (Path file : List.of(DASHBOARD, DASHBOARD.resolveSibling("02-candles-and-calls.json"))) {
            for (JsonNode panel : JsonMapper.INSTANCE.readTree(Files.readString(file)).path("panels")) {
                if (!panel.path("type").asText().equals("table") || !panel.path("fieldConfig").path("defaults")
                        .path("custom").path("cellOptions").path("wrapText").asBoolean()) {
                    continue;
                }
                String sql = panel.path("targets").get(0).path("rawQueryText").asText();
                for (String symbol : List.of("EXAMPLE", "NIFTYBEES", "NOSECTOR")) {
                    for (Map<String, Object> row : rows(sql.replace("$symbol", symbol))) {
                        for (Map.Entry<String, Object> cell : row.entrySet()) {
                            assertTrue(cell.getValue() != null, file.getFileName() + " panel "
                                    + panel.path("id").asInt() + ", " + symbol + ": " + cell.getKey() + " is null");
                        }
                    }
                }
                checked++;
            }
        }
        assertTrue(checked >= 4, "the about tables, the announcements and the summary; found " + checked);
    }

    @Test
    @DisplayName("the header: what the company does in the left half, the valuation tiles level with it in the right")
    void headerSideBySide() throws IOException {
        JsonNode about = null;
        JsonNode valuation = null;
        for (JsonNode panel : dashboard().path("panels")) {
            if (panel.path("id").asInt() == 1) {
                about = panel;
            } else if (panel.path("id").asInt() == 2) {
                valuation = panel;
            }
        }
        JsonNode left = about.path("gridPos");
        JsonNode right = valuation.path("gridPos");
        assertEquals(List.of(0, 12), List.of(left.path("x").asInt(), left.path("w").asInt()));
        assertEquals(List.of(12, 12), List.of(right.path("x").asInt(), right.path("w").asInt()));
        assertEquals(left.path("y").asInt(), right.path("y").asInt());
        assertEquals(left.path("h").asInt(), right.path("h").asInt());
        assertTrue(valuation.path("options").path("text").path("valueSize").asInt() <= 14,
                "fourteen tiles in half the width: seven to a row, small type");
    }

    @Test
    @DisplayName("the page runs: what the company does, quarterly results, shareholding, announcements and concalls, then the comparison")
    void sectionOrder() throws IOException {
        List<String> rows = new ArrayList<>();
        List<JsonNode> panels = new ArrayList<>();
        dashboard().path("panels").forEach(panels::add);
        panels.sort(java.util.Comparator.comparingInt(p -> p.path("gridPos").path("y").asInt()));
        for (JsonNode panel : panels) {
            if (panel.path("type").asText().equals("row")) {
                rows.add(panel.path("title").asText());
            }
        }
        assertEquals(List.of("Quarterly results", "Shareholding", "Announcements and concalls",
                "Compared with the other companies"), rows);
        for (int id : new int[]{14, 15, 16}) {
            JsonNode at = StreamSupport.stream(dashboard().path("panels").spliterator(), false)
                    .filter(p -> p.path("id").asInt() == id).findFirst().orElseThrow().path("gridPos");
            int y = at.path("y").asInt();
            int section = 0;
            int next = Integer.MAX_VALUE;
            for (JsonNode panel : panels) {
                if (panel.path("type").asText().equals("row")) {
                    int rowY = panel.path("gridPos").path("y").asInt();
                    if (panel.path("title").asText().equals("Announcements and concalls")) {
                        section = rowY;
                    } else if (rowY > section && section > 0 && rowY < next) {
                        next = rowY;
                    }
                }
            }
            assertTrue(y > section && y < next, id + " sits in its section");
        }
    }

    @Test
    @DisplayName("the cash flows a financial year at a time: the chart oldest first, the table newest first; a page read "
            + "again without them leaves none behind")
    void cashFlows() throws IOException {
        String page;
        try (InputStream company = getClass().getResourceAsStream("/screener/company-welspunliv.html");
             InputStream cash = getClass().getResourceAsStream("/screener/company-cash-flow.html")) {
            page = new String(company.readAllBytes(), StandardCharsets.UTF_8)
                    + new String(cash.readAllBytes(), StandardCharsets.UTF_8);
        }
        profiles.save(id("WELSPUNLIV"), ScreenerCompanyParser.profile(page), NOW);

        List<Map<String, Object>> table = panel(18, "WELSPUNLIV");
        assertEquals(10, table.size());
        assertEquals(List.of("Year", "Operating (₹ Cr)", "Investing (₹ Cr)", "Financing (₹ Cr)", "Net cash flow (₹ Cr)",
                "Free cash flow (₹ Cr)", "CFO/EBITDA"), List.copyOf(table.getFirst().keySet()));
        Map<String, Object> latest = table.getFirst();
        assertEquals("Mar 2026", latest.get("Year"));
        assertEquals(320.0, number(latest, "Operating (₹ Cr)"), 1e-9);
        assertEquals(-210.0, number(latest, "Investing (₹ Cr)"), 1e-9);
        assertEquals(-95.0, number(latest, "Financing (₹ Cr)"), 1e-9);
        assertEquals(130.0, number(latest, "Free cash flow (₹ Cr)"), 1e-9);
        assertEquals(104.0, number(latest, "CFO/EBITDA"), 1e-9);
        assertEquals("Mar 2017", table.getLast().get("Year"));

        List<Map<String, Object>> bars = panel(17, "WELSPUNLIV");
        assertEquals("Mar 2017", bars.getFirst().get("Year"), "the chart runs oldest to newest");
        assertEquals(List.of("Year", "Operating", "Investing", "Financing", "Free cash flow"),
                List.copyOf(bars.getFirst().keySet()));

        profiles.save(id("WELSPUNLIV"), welspun, NOW + 60);
        assertTrue(panel(18, "WELSPUNLIV").isEmpty(), "the page read again carried no cash flows");
    }

    @Test
    @DisplayName("the cash flows close the quarterly results section, side by side, above the links to the other pages")
    void cashFlowsInTheQuarterlySection() throws IOException {
        Map<Integer, JsonNode> at = new java.util.HashMap<>();
        dashboard().path("panels").forEach(p -> at.put(p.path("id").asInt(), p.path("gridPos")));
        int below = at.get(7).path("y").asInt() + at.get(7).path("h").asInt();
        assertEquals(List.of(0, below, 12, 12, below, 12), List.of(at.get(17).path("x").asInt(),
                at.get(17).path("y").asInt(), at.get(17).path("w").asInt(), at.get(18).path("x").asInt(),
                at.get(18).path("y").asInt(), at.get(18).path("w").asInt()), "right under the quarterly table");
        assertEquals(at.get(17).path("h").asInt(), at.get(18).path("h").asInt());
        assertEquals(below + at.get(17).path("h").asInt(), at.get(93).path("y").asInt(), "the links follow");
        assertTrue(at.get(93).path("y").asInt() < at.get(101).path("y").asInt(), "all before Shareholding");
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    /** WELSPUNLIV's page with the invented Documents section in place of its own. */
    private CompanyProfile withDocuments() throws IOException {
        try (InputStream page = getClass().getResourceAsStream("/screener/company-welspunliv.html");
             InputStream documents = getClass().getResourceAsStream("/screener/company-documents.html")) {
            return ScreenerCompanyParser.profile(new String(page.readAllBytes(), StandardCharsets.UTF_8)
                    + new String(documents.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private long id(String symbol) {
        return instruments.findOrCreate(symbol, "NSE", "CASH");
    }

    private static CompanyProfile.Quarter quarter(String period, double sales, double netProfit, double eps) {
        return new CompanyProfile.Quarter(YearMonth.parse(period), sales, netProfit, eps);
    }

    private static CompanyProfile company(String classification, double marketCapCr, List<CompanyProfile.Quarter> quarters) {
        YearMonth latest = quarters.isEmpty() ? null : quarters.getLast().period();
        return new CompanyProfile("A company.", classification, marketCapCr, 100.0, 120.0, 80.0, 20.0, 50.0, 1.0,
                15.0, 12.0, 1.0, 5.0, 0.5, 10.0, 10.0, 10.0, 10.0, latest, null, quarters, List.of(), List.of(),
                List.of());
    }

    private static CompanyProfile.Holding holding(String period, double promoters, double fiis, double diis,
                                                  double publicShare, double shareholders) {
        return new CompanyProfile.Holding(YearMonth.parse(period), promoters, fiis, diis, null, publicShare, null,
                shareholders);
    }

    private static CompanyProfile holdings(CompanyProfile.Holding... holdings) {
        CompanyProfile base = company("Industrials › Capital Goods › Industrial Products", 1_000.0, List.of());
        return new CompanyProfile(base.about(), base.classification(), base.marketCapCr(), base.price(),
                base.high52w(), base.low52w(), base.pe(), base.bookValue(), base.dividendYield(), base.roce(),
                base.roe(), base.faceValue(), base.epsTtm(), base.debtToEquity(), base.salesGrowthTtm(),
                base.salesGrowth3y(), base.profitGrowthTtm(), base.profitGrowth3y(), null,
                holdings[holdings.length - 1].period(), List.of(), List.of(holdings), List.of(), List.of());
    }

    private static double number(Map<String, Object> row, String column) {
        Object value = row.get(column);
        assertTrue(value instanceof Number, column + " was " + value + " in " + row);
        return ((Number) value).doubleValue();
    }

    private static Map<String, Object> only(List<Map<String, Object>> rows) {
        assertEquals(1, rows.size(), rows.toString());
        return rows.getFirst();
    }

    private static JsonNode dashboard() throws IOException {
        return JsonMapper.INSTANCE.readTree(Files.readString(DASHBOARD));
    }

    private static String symbolQuery() throws IOException {
        for (JsonNode variable : dashboard().path("templating").path("list")) {
            if (variable.path("name").asText().equals("symbol")) {
                return variable.path("query").asText();
            }
        }
        throw new AssertionError("no symbol picker");
    }

    private List<Map<String, Object>> panel(int id, String symbol) throws IOException {
        JsonNode target = StreamSupport.stream(dashboard().path("panels").spliterator(), false)
                .filter(p -> p.path("id").asInt() == id).findFirst().orElseThrow()
                .path("targets").get(0);
        String sql = target.path("rawQueryText").asText();
        assertEquals(sql, target.path("queryText").asText(), "panel " + id + ": the editor and the datasource read the same SQL");
        return rows(sql.replace("$symbol", symbol));
    }

    private List<Map<String, Object>> rows(String sql) {
        return database.read(connection -> {
            List<Map<String, Object>> rows = new ArrayList<>();
            try (var statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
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
