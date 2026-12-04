package com.stockanalyzer.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.stockanalyzer.util.JsonMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Company Details' two Fetch buttons. Grafana cannot run anything on the Mac, so each opens to show the command for the
 * symbol picked: the company's page at the top, and, under the concall summary with screener.in's limit beside it, the
 * summary.
 */
class CompanyFetchButtonsTest {

    private static final Path DASHBOARD = Path.of("grafana", "dashboards", "07-company-details.json");
    private static final Pattern TAG = Pattern.compile("<([a-z]+)[\\s>]");
    private static final Pattern STYLE = Pattern.compile("style=\"([^\"]*)\"");
    /** What Grafana 11.6's text panel keeps of these (its sanitizer's list); anything else is dropped without a word. */
    private static final Set<String> TAGS_KEPT = Set.of("div", "details", "summary", "code", "span");

    @Test
    @DisplayName("Fetch company details, across the top: the page read now, not the concall summary")
    void detailsAtTheTop() throws IOException {
        JsonNode panel = panel(91);
        assertEquals(0, panel.path("gridPos").path("y").asInt());
        assertEquals(0, panel.path("gridPos").path("x").asInt());
        String html = html(panel);
        assertTrue(html.contains(">Fetch company details</summary>"), html);
        assertTrue(html.contains(">~/projects/stock-analyzer/ops/bin/company.sh details '$symbol'</code>"), html);
        assertTrue(html.contains("Not the concall summary"), html);
        assertTrue(html.contains("Paste into Terminal on the Mac, then refresh this page"), html);
    }

    @Test
    @DisplayName("Fetch concall summary, right under the summary, with screener.in's limit of 10 in 30 days beside it")
    void summaryUnderTheSummary() throws IOException {
        JsonNode summary = panel(16);
        JsonNode panel = panel(92);
        assertEquals(summary.path("gridPos").path("y").asInt() + summary.path("gridPos").path("h").asInt(),
                panel.path("gridPos").path("y").asInt());
        assertEquals(24, panel.path("gridPos").path("w").asInt());
        String html = html(panel);
        assertTrue(html.contains(">Fetch concall summary</summary>"), html);
        assertTrue(html.contains(">~/projects/stock-analyzer/ops/bin/company.sh summary '$symbol'</code>"), html);
        assertTrue(html.contains("screener.in allows only 10 concall summaries in 30 days"), html);
        assertTrue(html.indexOf("⚠") > html.indexOf("</details>"), "the warning shows without opening the button");

        String empty = summary.path("targets").get(0).path("rawQueryText").asText();
        assertTrue(empty.contains("'Fetch concall summary, below.'") && !empty.contains("CanSlimMain summary"), empty);
    }

    @Test
    @DisplayName("the buttons are markup Grafana keeps, the page's panels do not overlap, and the script is there")
    void keptAndLaidOut() throws IOException {
        for (int id : new int[]{91, 92}) {
            String html = html(panel(id));
            Matcher tag = TAG.matcher(html);
            while (tag.find()) {
                assertTrue(TAGS_KEPT.contains(tag.group(1)), id + ": Grafana strips <" + tag.group(1) + ">");
            }
            Matcher style = STYLE.matcher(html);
            while (style.find()) {
                for (String declaration : style.group(1).split(";")) {
                    if (!declaration.isBlank()) {
                        String property = declaration.substring(0, declaration.indexOf(':')).trim();
                        assertTrue(StockLinksTest.KEPT_BY_GRAFANA.contains(property), id + ": Grafana drops " + property);
                    }
                }
            }
            assertTrue(panel(id).path("transparent").asBoolean(), "buttons on the page, not in a box");
        }

        List<JsonNode> panels = new ArrayList<>();
        dashboard().path("panels").forEach(panels::add);
        for (int a = 0; a < panels.size(); a++) {
            for (int b = a + 1; b < panels.size(); b++) {
                JsonNode p = panels.get(a).path("gridPos");
                JsonNode q = panels.get(b).path("gridPos");
                boolean apart = p.path("x").asInt() + p.path("w").asInt() <= q.path("x").asInt()
                        || q.path("x").asInt() + q.path("w").asInt() <= p.path("x").asInt()
                        || p.path("y").asInt() + p.path("h").asInt() <= q.path("y").asInt()
                        || q.path("y").asInt() + q.path("h").asInt() <= p.path("y").asInt();
                assertTrue(apart, "panels " + panels.get(a).path("id") + " and " + panels.get(b).path("id") + " overlap");
            }
        }
        assertTrue(Files.isExecutable(Path.of("ops", "bin", "company.sh")));
    }

    private static String html(JsonNode panel) {
        assertEquals("html", panel.path("options").path("mode").asText());
        return panel.path("options").path("content").asText();
    }

    private static JsonNode dashboard() throws IOException {
        return JsonMapper.INSTANCE.readTree(Files.readString(DASHBOARD));
    }

    private static JsonNode panel(int id) throws IOException {
        return StreamSupport.stream(dashboard().path("panels").spliterator(), false)
                .filter(p -> p.path("id").asInt() == id).findFirst().orElseThrow();
    }
}
