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
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every page that links to CAN SLIM links to Wedge Pop beside it, and a page with a symbol opens CAN SLIM, Wedge Pop
 * and Setups on that symbol, which each of those pages' symbol box then always holds.
 */
class CanSlimWedgePopLinksTest {

    private static final Path DASHBOARDS = Path.of("grafana", "dashboards");
    private static final String CANSLIM = "/d/stockanalyzer-canslim/";
    private static final String WEDGEPOP = "/d/stockanalyzer-wedgepop/";
    private static final String SETUPS = "/d/stockanalyzer-setups/";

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

    private static Map<String, JsonNode> dashboards() throws IOException {
        Map<String, JsonNode> all = new TreeMap<>();
        try (var files = Files.list(DASHBOARDS)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".json")).toList()) {
                all.put(file.getFileName().toString(), JsonMapper.INSTANCE.readTree(Files.readString(file)));
            }
        }
        return all;
    }

    private static boolean hasSymbol(JsonNode dashboard) {
        for (JsonNode variable : dashboard.path("templating").path("list")) {
            if (variable.path("name").asText().equals("symbol")) {
                return true;
            }
        }
        return false;
    }

    @Test
    @DisplayName("Wedge Pop sits right after CAN SLIM at the top of every page that links to CAN SLIM there")
    void wedgePopBesideCanSlim() throws IOException {
        int pages = 0;
        for (Map.Entry<String, JsonNode> page : dashboards().entrySet()) {
            List<String> titles = new ArrayList<>();
            page.getValue().path("links").forEach(link -> titles.add(link.path("title").asText()));
            int canSlim = titles.indexOf("CAN SLIM");
            if (canSlim < 0 || page.getValue().path("uid").asText().equals("stockanalyzer-wedgepop")) {
                continue;
            }
            pages++;
            assertEquals("Wedge Pop", canSlim + 1 < titles.size() ? titles.get(canSlim + 1) : null,
                    page.getKey() + ": " + titles);
        }
        assertTrue(pages >= 7, "the pages that link to CAN SLIM at the top: " + pages);
    }

    @Test
    @DisplayName("a page with a symbol opens CAN SLIM, Wedge Pop and Setups on it, from its top and its buttons alike")
    void theSymbolGoesAlong() throws IOException {
        int links = 0;
        for (Map.Entry<String, JsonNode> page : dashboards().entrySet()) {
            JsonNode dashboard = page.getValue();
            if (!hasSymbol(dashboard)) {
                continue;
            }
            for (JsonNode link : dashboard.path("links")) {
                String url = link.path("url").asText();
                if (url.startsWith(CANSLIM) || url.startsWith(WEDGEPOP) || url.startsWith(SETUPS)) {
                    links++;
                    assertTrue(link.path("includeVars").asBoolean() || url.contains("${symbol:queryparam}"),
                            page.getKey() + " " + link.path("title").asText() + ": " + url);
                }
            }
            for (JsonNode panel : dashboard.path("panels")) {
                String content = panel.path("options").path("content").asText("");
                var href = java.util.regex.Pattern.compile("href=\"((?:" + CANSLIM + "|" + WEDGEPOP + "|" + SETUPS
                        + ")[^\"]*)\"").matcher(content);
                while (href.find()) {
                    links++;
                    assertTrue(href.group(1).contains("${symbol:queryparam}"), page.getKey() + ": " + href.group(1));
                }
            }
        }
        assertTrue(links >= 15, "links checked: " + links);
    }

    @Test
    @DisplayName("CAN SLIM's and Wedge Pop's symbol boxes hold every stock the scans read, the page's own first")
    void symbolBoxesHoldEveryStock() throws IOException {
        database.inTransaction(connection -> {
            try (Statement s = connection.createStatement()) {
                s.executeUpdate("INSERT INTO instrument (id, symbol, exchange, segment) VALUES "
                        + "(1, 'SCORED', 'NSE', 'CASH'), (2, 'WEDGED', 'NSE', 'CASH'), (3, 'READ', 'NSE', 'CASH'), "
                        + "(4, 'RANKED', 'NSE', 'CASH')");
                s.executeUpdate("INSERT INTO canslim_run (id, run_at, as_of, screened, evaluated, market_symbol, "
                        + "market_state) VALUES (1, 1000, '2026-12-01', 1, 1, 'MKT', 'CONFIRMED_UPTREND')");
                s.executeUpdate("INSERT INTO canslim_score (run_id, instrument_id, source, as_of, close, letters, "
                        + "letters_passed, rs_rating, signal) VALUES (1, 1, 'TEST', '2026-12-01', 10, 'CANSLIM', 7, 90, "
                        + "'NONE')");
                s.executeUpdate("INSERT INTO wedge_pop_run (id, run_at, as_of, scanned) VALUES (1, 1000, '2026-12-01', 3)");
                s.executeUpdate("INSERT INTO wedge_pop_signal (run_id, instrument_id, signal, recent_pop, as_of, close, "
                        + "reason) VALUES (1, 2, 'NEAR_PIVOT', 0, '2026-12-01', 10, 'x')");
                s.executeUpdate("INSERT INTO stock_ema (instrument_id, as_of, close) VALUES "
                        + "(2, '2026-12-01', 10), (3, '2026-12-01', 10)");
                s.executeUpdate("INSERT INTO stock_rs (instrument_id, run_id, as_of, rs_rating, weighted_return) "
                        + "VALUES (4, 1, '2026-12-01', 50, 1.0)");
            }
        });

        assertEquals(List.of("SCORED", "RANKED", "READ", "WEDGED"), values("06-canslim.json"),
                "the scan's stocks first, then the others by RS");
        assertEquals(List.of("WEDGED", "READ", "SCORED"), values("13-wedge-pop.json"),
                "the stocks with a signal first, then every other one the scans read");
    }

    /** The symbol box's values, every sector chosen. */
    private List<String> values(String file) {
        String sql;
        try {
            JsonNode dashboard = JsonMapper.INSTANCE.readTree(Files.readString(DASHBOARDS.resolve(file)));
            JsonNode symbol = null;
            for (JsonNode variable : dashboard.path("templating").path("list")) {
                if (variable.path("name").asText().equals("symbol")) {
                    symbol = variable;
                }
            }
            sql = symbol.path("query").asText().replace("${sector:sqlstring}",
                    "SELECT name FROM sector UNION SELECT 'Unclassified'");
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        return database.read(connection -> {
            List<String> values = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(sql); ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    values.add(rs.getString("__value"));
                }
            }
            return values;
        });
    }
}
