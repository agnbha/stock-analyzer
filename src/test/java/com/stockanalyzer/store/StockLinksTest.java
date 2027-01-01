package com.stockanalyzer.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.stockanalyzer.util.JsonMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The row of buttons under each stock page's main chart, opening the symbol picked on the other stock pages:
 * Candles and Calls under its minute candles, Stock Trend under its daily candles, CAN SLIM under the symbol's chart,
 * Wedge Pop under the results chart below its candles.
 */
class StockLinksTest {

    private static final Path DASHBOARDS = Path.of("grafana", "dashboards");
    private static final Pattern BUTTON = Pattern.compile("<a href=\"([^\"]+)\"[^>]*>([^<]+)</a>");
    private static final Pattern CARRIED = Pattern.compile("\\$\\{(\\w+):queryparam}");
    private static final Pattern STYLE = Pattern.compile("style=\"([^\"]*)\"");
    /**
     * Of a style attribute, what Grafana 11.6's text panel keeps (its sanitizer's CSS list, plus the flex properties
     * Grafana adds to it); anything else is dropped without a word, and the buttons would lose their look.
     */
    static final Set<String> KEPT_BY_GRAFANA = Set.of("display", "flex-wrap", "gap", "align-items",
            "padding", "border", "border-radius", "background-color", "color", "text-decoration", "font-weight");

    private record Row(String page, int chart, List<String> buttons) {
    }

    private static final List<Row> ROWS = List.of(
            new Row("02-candles-and-calls.json", 20, List.of("CAN SLIM", "Wedge Pop", "Stock Trend", "Company Details")),
            new Row("04-stock-trend.json", 10, List.of("Candles and Calls", "CAN SLIM", "Wedge Pop", "Company Details")),
            new Row("06-canslim.json", 20, List.of("Candles and Calls", "Stock Trend", "Company Details",
                    "Company Announcements", "Wedge Pop", "Setups", "Watchlist")),
            // Wedge Pop's chart has its results-and-announcements chart (23) straight under it, on the same dates.
            new Row("13-wedge-pop.json", 23, List.of("Stock Trend", "Company Details", "Company Announcements",
                    "CAN SLIM", "Setups", "Watchlist")),
            // Company Details: under the cash flows' table (18), level with their chart, the last of the quarterly
            // results section.
            new Row("07-company-details.json", 18, List.of("Candles and Calls", "Stock Trend", "CAN SLIM", "Wedge Pop",
                    "Company Announcements")));

    /** A button named for what it shows of the stock rather than for its page: the page it opens. */
    private static final Map<String, String> PAGE_OF = Map.of("Company Announcements", "Announcements");

    @Test
    @DisplayName("each stock page has one row of buttons, straight under its chart, across the page")
    void oneRowUnderTheChart() throws IOException {
        for (Row row : ROWS) {
            JsonNode dashboard = dashboard(row.page());
            List<JsonNode> rows = buttonRows(dashboard);
            assertEquals(1, rows.size(), row.page());
            JsonNode panel = rows.getFirst();
            JsonNode at = panel.path("gridPos");
            JsonNode chart = panel(dashboard, row.chart()).path("gridPos");

            assertEquals(bottom(chart), at.path("y").asInt(), row.page() + ": straight after the chart");
            assertEquals(0, at.path("x").asInt(), row.page());
            assertEquals(24, at.path("w").asInt(), row.page() + ": one row, across the page");
            assertEquals("html", panel.path("options").path("mode").asText(), row.page());
            assertEquals("", panel.path("title").asText(), row.page() + ": a title would take half of the row");
            assertTrue(panel.path("transparent").asBoolean(), row.page() + ": buttons on the page, not in a box");
            assertNoOverlap(row.page(), dashboard);
        }
    }

    @Test
    @DisplayName("the buttons are the pages asked for, in order, each opening on the symbol picked")
    void eachButtonOpensItsPageOnTheSymbol() throws IOException {
        Map<String, JsonNode> byTitle = new HashMap<>();
        try (var files = Files.list(DASHBOARDS)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".json")).toList()) {
                JsonNode root = JsonMapper.INSTANCE.readTree(Files.readString(file));
                byTitle.put(root.path("title").asText(), root);
            }
        }
        for (Row row : ROWS) {
            JsonNode dashboard = dashboard(row.page());
            Set<String> own = variableNames(dashboard);
            List<String> titles = new ArrayList<>();
            Matcher button = BUTTON.matcher(buttonRows(dashboard).getFirst().path("options").path("content").asText());
            while (button.find()) {
                String href = button.group(1);
                String title = button.group(2);
                if (href.startsWith("/d/" + dashboard.path("uid").asText() + "/")) {
                    continue; // the page's own buttons (CAN SLIM's Daily and Weekly): CanSlimWeeklyTest
                }
                titles.add(title);
                JsonNode target = byTitle.get(PAGE_OF.getOrDefault(title, title));
                assertTrue(target != null, row.page() + ": no page called " + title);
                assertTrue(href.startsWith("/d/" + target.path("uid").asText() + "/"), title + ": " + href);

                Set<String> carried = new HashSet<>();
                for (String parameter : href.substring(href.indexOf('?') + 1).split("&")) {
                    Matcher variable = CARRIED.matcher(parameter);
                    assertTrue(variable.matches(),
                            title + ": only the page's own variables go along, never a fixed value or the time range: "
                                    + parameter);
                    carried.add(variable.group(1));
                }
                assertTrue(carried.contains("symbol"), title + " takes the symbol along: " + href);
                Set<String> shared = new HashSet<>(own);
                shared.retainAll(variableNames(target));
                shared.retainAll(Set.of("symbol", "detector", "sector"));
                if (!SCANS.contains(dashboard.path("uid").asText()) || !SCANS.contains(target.path("uid").asText())) {
                    shared.remove("sector"); // the sectors go along only among the four scan pages
                }
                assertEquals(shared, carried, title + ": the symbol, the detector where both pages have the box, and the sectors among the scan pages");
            }
            assertEquals(row.buttons(), titles, row.page());
        }
    }

    /** The scan pages, among which the Sector box goes along. */
    private static final Set<String> SCANS = Set.of("stockanalyzer-canslim", "stockanalyzer-wedgepop",
            "stockanalyzer-setups", "stockanalyzer-stage2");

    @Test
    @DisplayName("Candles and Calls' header is the menus; Yesterday's trading hours leads the row under the chart it sets")
    void companyDetailsMovedIntoTheRow() throws IOException {
        JsonNode dashboard = dashboard("02-candles-and-calls.json");
        List<String> top = new ArrayList<>();
        dashboard.path("links").forEach(link -> top.add(link.path("title").asText()));
        assertEquals(List.copyOf(HeaderLinkGroupsTest.GROUPS.keySet()), top);
        Matcher button = BUTTON.matcher(buttonRows(dashboard).getFirst().path("options").path("content").asText());
        assertTrue(button.find());
        assertTrue(button.group(2).endsWith("Yesterday's trading hours"), button.group(2));
    }

    @Test
    @DisplayName("Company Details opens the other stock pages from a row at the end of its Quarterly results section")
    void companyDetailsLinksBack() throws IOException {
        JsonNode dashboard = dashboard("07-company-details.json");
        JsonNode row = buttonRows(dashboard).getFirst();
        int y = row.path("gridPos").path("y").asInt();
        int quarterly = panel(dashboard, 100).path("gridPos").path("y").asInt();
        int shareholding = panel(dashboard, 101).path("gridPos").path("y").asInt();
        assertEquals("Quarterly results", panel(dashboard, 100).path("title").asText());
        assertTrue(quarterly < y && y + row.path("gridPos").path("h").asInt() == shareholding,
                "the last thing in Quarterly results, straight above Shareholding: " + y);
    }

    @Test
    @DisplayName("the buttons use only styles Grafana keeps")
    void onlyStylesGrafanaKeeps() throws IOException {
        for (Row row : ROWS) {
            Matcher style = STYLE.matcher(buttonRows(dashboard(row.page())).getFirst()
                    .path("options").path("content").asText());
            int checked = 0;
            while (style.find()) {
                // A variable in a style (the look of the button picked) is checked where it is defined.
                for (String declaration : style.group(1).replaceAll("\\$\\{\\w+}", "").split(";")) {
                    if (declaration.isBlank()) {
                        continue;
                    }
                    String property = declaration.substring(0, declaration.indexOf(':')).trim();
                    assertTrue(KEPT_BY_GRAFANA.contains(property), row.page() + ": Grafana drops " + property);
                    checked++;
                }
            }
            assertTrue(checked > 10, row.page() + ": the row and its buttons are styled");
            assertFalse(buttonRows(dashboard(row.page())).getFirst().path("options").path("content").asText()
                    .contains("<script"), row.page());
        }
    }

    private static List<JsonNode> buttonRows(JsonNode dashboard) {
        List<JsonNode> rows = new ArrayList<>();
        for (JsonNode panel : dashboard.path("panels")) {
            if (panel.path("type").asText().equals("text") && BUTTON.matcher(
                    panel.path("options").path("content").asText()).find()) {
                rows.add(panel);
            }
        }
        return rows;
    }

    private static void assertNoOverlap(String page, JsonNode dashboard) {
        List<JsonNode> panels = new ArrayList<>();
        dashboard.path("panels").forEach(panels::add);
        for (int a = 0; a < panels.size(); a++) {
            for (int b = a + 1; b < panels.size(); b++) {
                JsonNode p = panels.get(a).path("gridPos");
                JsonNode q = panels.get(b).path("gridPos");
                boolean apart = p.path("x").asInt() + p.path("w").asInt() <= q.path("x").asInt()
                        || q.path("x").asInt() + q.path("w").asInt() <= p.path("x").asInt()
                        || bottom(p) <= q.path("y").asInt()
                        || bottom(q) <= p.path("y").asInt();
                assertTrue(apart, page + ": panels " + panels.get(a).path("id") + " and "
                        + panels.get(b).path("id") + " overlap");
            }
        }
    }

    private static Set<String> variableNames(JsonNode dashboard) {
        Set<String> names = new HashSet<>();
        dashboard.path("templating").path("list").forEach(v -> names.add(v.path("name").asText()));
        return names;
    }

    private static JsonNode panel(JsonNode dashboard, int id) {
        for (JsonNode panel : dashboard.path("panels")) {
            if (panel.path("id").asInt() == id) {
                return panel;
            }
        }
        throw new AssertionError("no panel " + id);
    }

    private static int bottom(JsonNode gridPos) {
        return gridPos.path("y").asInt() + gridPos.path("h").asInt();
    }

    private static JsonNode dashboard(String page) throws IOException {
        return JsonMapper.INSTANCE.readTree(Files.readString(DASHBOARDS.resolve(page)));
    }
}
