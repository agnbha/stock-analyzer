package com.stockanalyzer.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.stockanalyzer.announcements.Announcement;
import com.stockanalyzer.announcements.AnnouncementMarker;
import com.stockanalyzer.canslim.CanSlimScore;
import com.stockanalyzer.canslim.CanSlimSignal;
import com.stockanalyzer.canslim.CompanyProfile;
import com.stockanalyzer.canslim.MarketAssessment;
import com.stockanalyzer.canslim.MarketState;
import com.stockanalyzer.canslim.PriceAction;
import com.stockanalyzer.store.AnnouncementRepository.Marked;
import com.stockanalyzer.store.jdbc.SqliteAnnouncementRepository;
import com.stockanalyzer.store.jdbc.SqliteCanSlimRepository;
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
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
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
    /** The Symbol box's choice, first after All, for every stock on CAN SLIM's lists. */
    private static final String CAN_SLIM = "'CAN SLIM symbols'";
    /** The choice after it, for every stock on Wedge Pop's lists. */
    private static final String WEDGE_POP = "'Wedge Pop symbols'";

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
        return new Announcement(id, "NSE", symbol, company, category,
                LocalDateTime.of(day, java.time.LocalTime.of(hour, 30)).atZone(IST).toEpochSecond(),
                text != null ? text : company + " has informed the Exchange about " + category, url);
    }

    @Test
    @DisplayName("the table: newest first, NSE's line, the mark, the sector, the document's link; no filing without a symbol")
    void table() throws IOException {
        List<Map<String, Object>> rows = rows(4, ALL_SECTORS, ALL, ALL, ALL);

        assertEquals(List.of("BOLT", "ACME", "CRANE"), column(rows, "Symbol"), "the last week, newest first");
        assertEquals(List.of("When", "Symbol", "Company", "Sector", "Subject", "Impact", "Summary", "Filing", "Exchange",
                "url", "Why marked"), new ArrayList<>(rows.getFirst().keySet()));
        assertEquals(List.of("NSE", "NSE", "NSE"), column(rows, "Exchange"));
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
    @DisplayName("BSE's filings: a copy of an NSE filing is listed once, as NSE's; one only BSE put out, or of a company only BSE lists, under BSE")
    void bseFilings() throws IOException {
        new SqliteCompanyProfileRepository(database).save(new SqliteInstrumentRepository(database)
                .findOrCreate("EMBER", "BSE", "CASH"), profile("Specialty Chemicals"), 1);
        AnnouncementMarker marker = new AnnouncementMarker();
        List<Marked> filings = new ArrayList<>();
        for (Announcement a : List.of(
                bse("b1", "ACME", 10, 33, "Investor Presentation", "Acme Ltd won an order worth Rs 120 crore."),
                bse("b2", "EMBER", 14, 0, "Updates", "Ember Ltd receives Letter of Award worth Rs 15 crore."),
                bse("b3", "BOLT", 15, 0, "Disclosure under SEBI Takeover Regulations",
                        "The Exchange has received the disclosure under Regulation 29(2) of SEBI (SAST)"))) {
            filings.add(new Marked(a, marker.mark(a.category(), a.text())));
        }
        SqliteAnnouncementRepository repository = new SqliteAnnouncementRepository(database);
        repository.save(filings, 2);
        assertEquals(1, repository.pairTwins(DAY.minusDays(7).atStartOfDay(IST).toEpochSecond(), 30 * 60));

        List<Map<String, Object>> rows = rows(4, ALL_SECTORS, ALL, ALL, ALL);
        assertEquals(List.of("BOLT", "BOLT", "EMBER", "ACME", "CRANE"), column(rows, "Symbol"));
        assertEquals(List.of("NSE", "BSE", "BSE", "NSE, BSE", "NSE"), column(rows, "Exchange"));
        assertEquals("Chemicals", rows.get(2).get("Sector"), "a company only BSE lists takes its sector all the same");
        assertEquals(5, ((Number) rows(2, ALL_SECTORS, ALL, ALL, ALL).getFirst().get("Announcements")).intValue(),
                "the counts are of the filings listed");
        assertEquals(5, rows(3, ALL_SECTORS, ALL, ALL, ALL).stream()
                .mapToInt(r -> ((Number) r.get("Positive")).intValue() + ((Number) r.get("Negative")).intValue()
                        + ((Number) r.get("Neither")).intValue()).sum(), "and so are the bars");
        JsonNode category = StreamSupport.stream(dashboard("12-announcements.json").path("templating").path("list")
                .spliterator(), false).filter(v -> v.path("name").asText().equals("category")).findFirst().orElseThrow();
        List<String> subjects = select(category.path("query").asText());
        assertTrue(subjects.contains("Disclosure under SEBI Takeover Regulations") && subjects.contains("Updates")
                && !subjects.contains("Investor Presentation"), "not the subject of a copy that is not listed: " + subjects);
    }

    /** A filing from BSE's feed, under the symbol the poller gives it. */
    private static Announcement bse(String id, String symbol, int hour, int minute, String category, String text) {
        return new Announcement(id, "BSE", symbol, symbol + " Ltd", category,
                LocalDateTime.of(DAY, java.time.LocalTime.of(hour, minute)).atZone(IST).toEpochSecond(), text,
                "https://bse.example/" + id + ".pdf");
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
        assertEquals(List.of("CAN SLIM symbols", "Wedge Pop symbols", "ACME"), select(variables.get("symbol").path("query")
                .asText().replace("${sector:sqlstring}", "'Chemicals'")),
                "CAN SLIM's and Wedge Pop's choices whatever the sectors, ahead of the names");
        assertEquals(List.of("CAN SLIM symbols", "Wedge Pop symbols", "ACME", "BOLT", "CRANE", "DELTA", "EMBER"),
                select(variables.get("symbol").path("query").asText().replace("${sector:sqlstring}", ALL_SECTORS)),
                "every stock held, filed or not, and a company that filed without being held: Grafana drops a symbol a "
                        + "link brings that is not among the box's choices and shows All instead");
        assertEquals(4, select(variables.get("category").path("query").asText()).size());
        assertEquals("Positive : 1,Negative : -1,Neither : 0", variables.get("impact").path("query").asText());
    }

    @Test
    @DisplayName("CAN SLIM symbols: the stocks on CAN SLIM's three lists after its last scan, in the sectors picked, with any picked beside it")
    void canSlimSymbols() throws IOException {
        Map<Long, CanSlimScore> scores = new LinkedHashMap<>();
        score(scores, "ACME", CanSlimSignal.WATCH_SETUP, 91, -2.0);
        score(scores, "BOLT", CanSlimSignal.NONE, 60, -2.0);            // weak: on no list
        score(scores, "BREAKER", CanSlimSignal.BUY_BREAKOUT, 95, 2.0);
        score(scores, "INZONE", CanSlimSignal.BUY_ZONE, 93, 3.0);
        score(scores, "RUNAWAY", CanSlimSignal.EXTENDED, 90, 9.0);
        score(scores, "WAITER", CanSlimSignal.AVOID_MARKET, 88, -1.0);
        score(scores, "SLUMP", CanSlimSignal.PULLBACK, 84, -8.0);       // pulled back within its base, after Extended
        score(scores, "STRONG", CanSlimSignal.NONE, 86, -3.0);          // a strong chart the buy rules do not flag
        score(scores, "STOPPED", CanSlimSignal.SELL_STOP_LOSS, 40, null);
        score(scores, "BROKEN", CanSlimSignal.SELL_TREND_BREAK, 50, null);
        score(scores, "SPENT", CanSlimSignal.SELL_CLIMAX, 97, null);
        score(scores, "FARAWAY", CanSlimSignal.NONE, 92, -12.0);        // its pivot too far off: on no list
        score(scores, "WEAKLING", CanSlimSignal.NONE, 70, -2.0);        // RS under 80: on no list
        MarketAssessment market = new MarketAssessment("IDX", DAY, MarketState.CONFIRMED_UPTREND, 100.0, 95.0, null, 0,
                "test");
        new SqliteCanSlimRepository(database).saveRun(1_794_000_000L, "q", scores.size(), market, scores);
        AnnouncementMarker marker = new AnnouncementMarker();
        List<Marked> filings = new ArrayList<>();
        int id = 100;
        for (String symbol : List.of("BREAKER", "INZONE", "RUNAWAY", "WAITER", "SLUMP", "STRONG", "STOPPED", "BROKEN",
                "SPENT", "FARAWAY", "WEAKLING")) {
            Announcement a = filing(String.valueOf(id++), symbol, DAY, 8, "Press Release", symbol + " Ltd said a thing.", null);
            filings.add(new Marked(a, marker.mark(a.category(), a.text())));
        }
        new SqliteAnnouncementRepository(database).save(filings, 2);

        Set<String> lists = canSlimLists();
        assertEquals(new TreeSet<>(List.of("ACME", "BREAKER", "INZONE", "RUNAWAY", "WAITER", "SLUMP", "STRONG", "STOPPED",
                "BROKEN", "SPENT")), lists, "the CAN SLIM page's own three queries");
        assertEquals(lists, new TreeSet<>(column(rows(4, ALL_SECTORS, CAN_SLIM, ALL, ALL), "Symbol")),
                "the same stocks as the CAN SLIM page lists, read by its own queries, so the two cannot drift apart");
        Set<String> withBolt = new TreeSet<>(lists);
        withBolt.add("BOLT");
        assertEquals(withBolt, new TreeSet<>(column(rows(4, ALL_SECTORS, CAN_SLIM + ",'BOLT'", ALL, ALL), "Symbol")),
                "a symbol picked beside it is added");
        assertEquals(List.of("ACME"), column(rows(4, "'Chemicals'", CAN_SLIM, ALL, ALL), "Symbol"),
                "the Sector box still narrows it");
        assertEquals(lists.size(), ((Number) rows(2, ALL_SECTORS, CAN_SLIM, ALL, ALL).getFirst().get("Announcements"))
                .intValue(), "the counts are of the same filings");
        assertEquals(lists.size(), rows(3, ALL_SECTORS, CAN_SLIM, ALL, ALL).stream()
                .mapToInt(r -> ((Number) r.get("Positive")).intValue() + ((Number) r.get("Negative")).intValue()
                        + ((Number) r.get("Neither")).intValue()).sum(), "and so are the bars");
    }

    /** One scored stock, as the scan saves it: a base {@code pctFromPivot} under or over its pivot, or none. */
    private void score(Map<Long, CanSlimScore> scores, String symbol, CanSlimSignal signal, int rs, Double pctFromPivot) {
        long id = new SqliteInstrumentRepository(database).findOrCreate(symbol, "NSE", "CASH");
        PriceAction.Base base = pctFromPivot == null ? null
                : new PriceAction.Base(DAY.minusDays(60), 200.0, 40, 12.0, 30.0, pctFromPivot,
                        PriceAction.Pattern.FLAT_BASE, DAY.minusDays(60), 200.0);
        PriceAction action = new PriceAction(DAY, 300, 196.0, 196.0, null, null, null, 1.2, null, 196.0, 1.0, 1.5, null,
                null, null, base, null, null, null, false);
        CanSlimScore.Letters letters = new CanSlimScore.Letters(true, true, true, true, rs >= 80, true, true);
        scores.put(id, new CanSlimScore(symbol, CanSlimScore.Source.MARKET, letters, 30.0, 25.0, 22.0, 9.0, 0.5, rs,
                action, null, signal, "reason for " + symbol, Map.of()));
    }

    /** Every symbol on the CAN SLIM page's buy, strong-chart and ended-rally lists, by those panels' own queries. */
    @Test
    @DisplayName("Wedge Pop symbols: the stocks on Wedge Pop's three lists after its last scan, in the sectors picked, with any picked beside it")
    void wedgePopSymbols() throws IOException {
        SqliteInstrumentRepository instruments = new SqliteInstrumentRepository(database);
        Map<String, String> signals = new LinkedHashMap<>();
        signals.put("BREAKER", "BUY_RANGE");
        signals.put("INZONE", "NEAR_PIVOT");
        signals.put("SLUMP", "PULLBACK");
        signals.put("RUNNER", "IN_TREND");      // popped within 10 sessions: on the popped list
        signals.put("STOPPED", "SELL_FAILED");
        signals.put("DROPPED", "SELL_WEDGE_DROP");
        signals.put("TOPPED", "SELL_TOP");
        signals.put("OLDPOP", "IN_TREND");      // popped longer ago: on no list
        signals.put("ENDED", "POP_ENDED");      // on no list
        Map<String, Long> ids = new LinkedHashMap<>();
        signals.keySet().forEach(symbol -> ids.put(symbol, instruments.findOrCreate(symbol, "NSE", "CASH")));
        database.inTransaction(connection -> {
            try (Statement s = connection.createStatement()) {
                s.executeUpdate("INSERT INTO wedge_pop_run (id, run_at, as_of, scanned) VALUES (1, 1794000000, '"
                        + DAY + "', 10)");
            }
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO wedge_pop_signal (run_id, instrument_id, signal, recent_pop, as_of, close, reason)
                    VALUES (1, ?, ?, ?, ?, 100, 'x')""")) {
                for (Map.Entry<String, String> stock : signals.entrySet()) {
                    insert.setLong(1, ids.get(stock.getKey()));
                    insert.setString(2, stock.getValue());
                    insert.setInt(3, stock.getKey().equals("RUNNER") || stock.getKey().equals("BREAKER") ? 1 : 0);
                    insert.setString(4, DAY.toString());
                    insert.executeUpdate();
                }
            }
        });
        AnnouncementMarker marker = new AnnouncementMarker();
        List<Marked> filings = new ArrayList<>();
        int id = 300;
        for (String symbol : signals.keySet()) {
            Announcement a = filing(String.valueOf(id++), symbol, DAY, 8, "Press Release", symbol + " Ltd said a thing.", null);
            filings.add(new Marked(a, marker.mark(a.category(), a.text())));
        }
        new SqliteAnnouncementRepository(database).save(filings, 2);

        Set<String> lists = wedgePopLists();
        assertEquals(new TreeSet<>(List.of("BREAKER", "INZONE", "SLUMP", "RUNNER", "STOPPED", "DROPPED", "TOPPED")), lists,
                "the Wedge Pop page's own three queries");
        assertEquals(lists, new TreeSet<>(column(rows(4, ALL_SECTORS, WEDGE_POP, ALL, ALL), "Symbol")),
                "the same stocks as the Wedge Pop page lists, read by its own queries, so the two cannot drift apart");
        Set<String> withBolt = new TreeSet<>(lists);
        withBolt.add("BOLT");
        assertEquals(withBolt, new TreeSet<>(column(rows(4, ALL_SECTORS, WEDGE_POP + ",'BOLT'", ALL, ALL), "Symbol")),
                "a symbol picked beside it is added");
        assertEquals(List.of(), column(rows(4, "'Chemicals'", WEDGE_POP, ALL, ALL), "Symbol"),
                "the Sector box still narrows it");
        assertEquals(lists.size(), ((Number) rows(2, ALL_SECTORS, WEDGE_POP, ALL, ALL).getFirst().get("Announcements"))
                .intValue(), "the counts are of the same filings");
    }

    private Set<String> wedgePopLists() throws IOException {
        Set<String> listed = new TreeSet<>();
        int panels = 0;
        for (JsonNode panel : dashboard("13-wedge-pop.json").path("panels")) {
            if (List.of(10, 11, 12).contains(panel.path("id").asInt())) {
                panels++;
                // The Symbol column: a Watch column comes first.
                listed.addAll(select("SELECT \"Symbol\" FROM (" + panel.path("targets").get(0).path("queryText").asText()
                        .replace("${sector:sqlstring}", ALL_SECTORS).replace("${watched:sqlstring}", "'-'") + ")"));
            }
        }
        assertEquals(3, panels);
        return listed;
    }

    private Set<String> canSlimLists() throws IOException {
        Set<String> listed = new TreeSet<>();
        int panels = 0;
        for (JsonNode panel : dashboard("06-canslim.json").path("panels")) {
            if (List.of(10, 11, 12).contains(panel.path("id").asInt())) {
                panels++;
                // The Symbol column: a Watch column comes first.
                listed.addAll(select("SELECT \"Symbol\" FROM (" + panel.path("targets").get(0).path("queryText").asText()
                        .replace("${sector:sqlstring}", ALL_SECTORS).replace("${watched:sqlstring}", "'-'") + ")"));
            }
        }
        assertEquals(3, panels);
        return listed;
    }

    @Test
    @DisplayName("CAN SLIM's Market menu opens the page; the buttons on Company Details and under CAN SLIM's chart open it on the company")
    void links() throws IOException {
        JsonNode page = dashboard("12-announcements.json");
        assertTrue(HeaderLinkGroupsTest.reaches(dashboard("06-canslim.json"), page));
        String company = StreamSupport.stream(dashboard("07-company-details.json").path("panels").spliterator(), false)
                .filter(p -> p.path("id").asInt() == 93).findFirst().orElseThrow().path("options").path("content").asText();
        assertTrue(company.contains("<a href=\"/d/stockanalyzer-announcements/announcements?${symbol:queryparam}\""),
                "carries the symbol picked");

        String buttons = StreamSupport.stream(dashboard("06-canslim.json").path("panels").spliterator(), false)
                .filter(p -> p.path("id").asInt() == 22).findFirst().orElseThrow().path("options").path("content").asText();
        assertTrue(buttons.contains("<a href=\"/d/stockanalyzer-announcements/announcements?${symbol:queryparam}\""),
                "the symbol on the chart, and no time range: the page's own 3 months");
        assertTrue(buttons.indexOf(">Company Details</a>") < buttons.indexOf(">Company Announcements</a>"), buttons);

        // Its own row, between the chart and the list: the stock picked on CAN SLIM, Wedge Pop and Company Details.
        JsonNode row = StreamSupport.stream(page.path("panels").spliterator(), false)
                .filter(p -> p.path("id").asInt() == 5).findFirst().orElseThrow();
        assertEquals(10, row.path("gridPos").path("y").asInt(), "under the counts and the chart");
        String own = row.path("options").path("content").asText();
        for (String target : List.of("/d/stockanalyzer-canslim/can-slim?${symbol:queryparam}\"",
                "/d/stockanalyzer-wedgepop/wedge-pop?${symbol:queryparam}\"",
                "/d/stockanalyzer-company/company-details?${symbol:queryparam}\"")) {
            assertTrue(own.contains("<a href=\"" + target), target);
        }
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
    @DisplayName("the header's Market menu opens the market pages, each on its own range")
    void marketLinks() throws IOException {
        JsonNode page = dashboard("12-announcements.json");
        for (String other : List.of("08-markets.json", "09-institutional.json", "10-market-watch.json")) {
            assertTrue(HeaderLinkGroupsTest.reaches(page, dashboard(other)), other);
        }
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
