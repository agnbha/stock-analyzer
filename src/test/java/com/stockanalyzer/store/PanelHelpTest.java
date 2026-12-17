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
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A panel's description shows in a tooltip that Grafana neither scrolls nor lets a description make scroll (its
 * sanitizer drops {@code overflow}), so a long one runs off the screen. Every description is kept short enough to read
 * there; the whole explanation of a panel that needs more is a section of the Help page, which the description links to.
 */
class PanelHelpTest {

    private static final Path DASHBOARDS = Path.of("grafana", "dashboards");
    /** About twenty lines of the 400-pixel tooltip. */
    private static final int LONGEST = 1000;

    @Test
    @DisplayName("every panel description fits in its tooltip, and a link to the Help page goes to a section of it")
    void descriptionsFit() throws IOException {
        Map<Integer, String> linked = new HashMap<>();
        for (Path file : dashboards()) {
            for (JsonNode panel : panels(JsonMapper.INSTANCE.readTree(Files.readString(file)).path("panels"))) {
                String description = panel.path("description").asText();
                String where = file.getFileName() + " panel " + panel.path("id").asInt();
                assertTrue(description.length() <= LONGEST, where + " has a description of " + description.length()
                        + " characters: move the whole of it to a section of " + PanelHelp.HELP + " and link to it");
                Matcher link = PanelHelp.LINK.matcher(description);
                if (link.find()) {
                    int section = Integer.parseInt(link.group(1));
                    assertEquals(null, linked.put(section, where), "one panel to a section: " + section);
                    JsonNode help = PanelHelp.section(section);
                    assertNotNull(help, where + " links to a Help section that is not there: " + section);
                    String content = help.path("options").path("content").asText();
                    assertTrue(content.length() > description.length(), where + ": the section says more");
                    assertFalse(content.contains("$"), where + ": the Help page has no variables to fill in");
                }
            }
        }
        JsonNode help = JsonMapper.INSTANCE.readTree(Files.readString(PanelHelp.HELP));
        assertEquals("stockanalyzer-help", help.path("uid").asText());
        List<Integer> sections = new ArrayList<>();
        for (JsonNode panel : help.path("panels")) {
            if ("text".equals(panel.path("type").asText()) && panel.path("id").asInt() != 1) {
                sections.add(panel.path("id").asInt());
            }
        }
        assertFalse(sections.isEmpty());
        for (int section : sections) {
            assertTrue(linked.containsKey(section), "a Help section no panel links to: " + section);
        }
    }

    @Test
    @DisplayName("the Help page's sections stand one under another, in rows named for their pages, none collapsed")
    void layout() throws IOException {
        JsonNode help = JsonMapper.INSTANCE.readTree(Files.readString(PanelHelp.HELP));
        int y = 0;
        for (JsonNode panel : help.path("panels")) {
            JsonNode grid = panel.path("gridPos");
            assertEquals(y, grid.path("y").asInt(), "panel " + panel.path("id").asInt());
            assertEquals(24, grid.path("w").asInt());
            y += grid.path("h").asInt();
            if ("row".equals(panel.path("type").asText())) {
                assertFalse(panel.path("collapsed").asBoolean(), "a section in a collapsed row cannot be opened alone");
                assertTrue(panel.path("panels").isEmpty());
            }
        }
    }

    private static List<Path> dashboards() throws IOException {
        try (var files = Files.list(DASHBOARDS)) {
            return files.filter(f -> f.toString().endsWith(".json")).sorted().toList();
        }
    }

    private static List<JsonNode> panels(JsonNode list) {
        List<JsonNode> all = new ArrayList<>();
        for (JsonNode panel : list) {
            all.add(panel);
            all.addAll(panels(panel.path("panels")));
        }
        return all;
    }
}
