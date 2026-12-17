package com.stockanalyzer.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.stockanalyzer.util.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A panel's whole explanation: its description, and where that links to the Help page (because the whole of it is too
 * long for a tooltip), the section there it links to.
 */
public final class PanelHelp {

    public static final Path HELP = Path.of("grafana", "dashboards", "15-help.json");
    public static final Pattern LINK = Pattern.compile("\\]\\(/d/stockanalyzer-help/help\\?viewPanel=panel-(\\d+)\\)");

    private PanelHelp() {
    }

    public static String text(JsonNode panel) {
        String description = panel.path("description").asText();
        Matcher link = LINK.matcher(description);
        if (!link.find()) {
            return description;
        }
        JsonNode section = section(Integer.parseInt(link.group(1)));
        if (section == null) {
            throw new AssertionError("no Help section " + link.group(1));
        }
        return description + "\n\n" + section.path("options").path("content").asText();
    }

    /** The description without its link to the Help page. */
    public static String withoutLink(String description) {
        return description.replaceAll("\\n\\n\\[[^\\]]*" + LINK.pattern() + "$", "");
    }

    public static JsonNode section(int id) {
        try {
            for (JsonNode panel : JsonMapper.INSTANCE.readTree(Files.readString(HELP)).path("panels")) {
                if (panel.path("id").asInt() == id && "text".equals(panel.path("type").asText())) {
                    return panel;
                }
            }
            return null;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
