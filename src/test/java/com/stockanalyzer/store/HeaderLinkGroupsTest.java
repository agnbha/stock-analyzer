package com.stockanalyzer.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.stockanalyzer.util.JsonMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The header of every page: four menus, Market, Setups, Analysis and Actions, in that order, each listing the pages
 * tagged for it. Grafana fills a menu from the dashboards carrying its tag, alphabetically, and leaves out the page it
 * is on. Links that open the symbol picked on another page are in a row of buttons in the page itself, not here.
 */
class HeaderLinkGroupsTest {

    private static final Path DASHBOARDS = Path.of("grafana", "dashboards");
    /** Each menu, its tag, and the pages in it, by title. */
    static final Map<String, Map.Entry<String, List<String>>> GROUPS = new LinkedHashMap<>();

    static {
        GROUPS.put("Market", Map.entry("nav-market", List.of("Announcements", "Bonds and Commodities",
                "Institutional Investment", "Liquidity and Float", "Market Watch")));
        GROUPS.put("Setups", Map.entry("nav-setups", List.of("CAN SLIM", "Setups", "Wedge Pop")));
        GROUPS.put("Analysis", Map.entry("nav-analysis", List.of("Company Details", "Stock Trend")));
        GROUPS.put("Actions", Map.entry("nav-actions", List.of("Candles and Calls", "Watchlist")));
    }

    @Test
    @DisplayName("every page's header is the four menus, in the same order, and nothing else")
    void everyPage() throws IOException {
        Map<String, JsonNode> pages = pages();
        assertEquals(15, pages.size());
        for (Map.Entry<String, JsonNode> page : pages.entrySet()) {
            List<String> titles = new ArrayList<>();
            for (JsonNode link : page.getValue().path("links")) {
                String title = link.path("title").asText();
                titles.add(title);
                String where = page.getKey() + " " + title;
                assertEquals("dashboards", link.path("type").asText(), where);
                assertTrue(link.path("asDropdown").asBoolean(), where + ": a menu");
                assertEquals(List.of(GROUPS.get(title).getKey()), tags(link.path("tags")), where);
                assertFalse(link.path("keepTime").asBoolean(), where + ": each page opens on its own range");
                assertFalse(link.path("includeVars").asBoolean(),
                        where + ": a page's boxes mean other things elsewhere, and the Watch click must not go along");
                assertFalse(link.path("targetBlank").asBoolean(), where);
            }
            assertEquals(List.copyOf(GROUPS.keySet()), titles, page.getKey());
        }
    }

    @Test
    @DisplayName("each menu holds the pages asked for, and a page sits in one menu at most")
    void menus() throws IOException {
        Map<String, List<String>> found = new TreeMap<>();
        for (JsonNode page : pages().values()) {
            List<String> navTags = tags(page.path("tags")).stream().filter(t -> t.startsWith("nav-")).toList();
            assertTrue(navTags.size() <= 1, page.path("title").asText() + ": " + navTags);
            navTags.forEach(t -> found.computeIfAbsent(t, k -> new ArrayList<>()).add(page.path("title").asText()));
        }
        Map<String, List<String>> wanted = new TreeMap<>();
        GROUPS.values().forEach(g -> wanted.put(g.getKey(), g.getValue()));
        found.values().forEach(list -> list.sort(String.CASE_INSENSITIVE_ORDER));
        assertEquals(wanted, found);
    }

    /** Whether a page's header has a menu that lists the other page. */
    static boolean reaches(JsonNode from, JsonNode to) {
        if (from.path("uid").asText().equals(to.path("uid").asText())) {
            return false;
        }
        List<String> targetTags = tags(to.path("tags"));
        for (JsonNode link : from.path("links")) {
            if (link.path("asDropdown").asBoolean() && targetTags.containsAll(tags(link.path("tags")))) {
                return true;
            }
        }
        return false;
    }

    private static List<String> tags(JsonNode array) {
        List<String> tags = new ArrayList<>();
        array.forEach(t -> tags.add(t.asText()));
        return tags;
    }

    private static Map<String, JsonNode> pages() throws IOException {
        Map<String, JsonNode> pages = new TreeMap<>();
        try (var files = Files.list(DASHBOARDS)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".json")).toList()) {
                pages.put(file.getFileName().toString(), JsonMapper.INSTANCE.readTree(Files.readString(file)));
            }
        }
        return pages;
    }

    static JsonNode page(String file) throws IOException {
        return JsonMapper.INSTANCE.readTree(Files.readString(DASHBOARDS.resolve(file)));
    }

}
