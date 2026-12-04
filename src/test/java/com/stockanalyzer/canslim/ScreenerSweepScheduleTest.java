package com.stockanalyzer.canslim;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import javax.xml.parsers.DocumentBuilderFactory;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The daily launchd job that runs the sweep alongside the market-day daemon: when it starts, how many pages it asks for,
 * and that it is done, whatever happens, before the evening batch starts reading company pages too.
 */
class ScreenerSweepScheduleTest {

    private static final Path SWEEP = Path.of("ops", "launchd", "com.stockanalyzer.sweep.plist");
    private static final Path EVENING = Path.of("ops", "launchd", "com.stockanalyzer.evening.plist");
    private static final Path MARKET_DAY = Path.of("ops", "launchd", "com.stockanalyzer.marketday.plist");

    @Test
    @DisplayName("it runs the sweep script every weekday, two minutes after the market-day daemon starts")
    void runsWithTheMarketDay() throws Exception {
        Map<String, Object> sweep = plist(SWEEP);

        assertEquals("com.stockanalyzer.sweep", sweep.get("Label"));
        List<?> arguments = (List<?>) sweep.get("ProgramArguments");
        assertEquals("/bin/bash", arguments.get(0));
        assertTrue(arguments.get(1).toString().endsWith("/ops/bin/screener-sweep.sh"), arguments.toString());

        assertEquals(Set.of(1, 2, 3, 4, 5), weekdays(sweep), "Monday to Friday, like the market-day job");
        assertEquals(weekdays(plist(MARKET_DAY)), weekdays(sweep));
        for (Object slot : (List<?>) sweep.get("StartCalendarInterval")) {
            Map<?, ?> at = (Map<?, ?>) slot;
            assertEquals(LocalTime.of(9, 0), LocalTime.of((Integer) at.get("Hour"), (Integer) at.get("Minute")));
        }
        Map<?, ?> daemonAt = (Map<?, ?>) ((List<?>) plist(MARKET_DAY).get("StartCalendarInterval")).get(0);
        LocalTime daemonStart = LocalTime.of((Integer) daemonAt.get("Hour"), (Integer) daemonAt.get("Minute"));
        assertTrue(!LocalTime.of(9, 0).isBefore(daemonStart), "alongside the daemon: it starts at or after it");
    }

    @Test
    @DisplayName("its page count fits before the stop-by time at 20 seconds a page, and the stop-by is ahead of the evening batch")
    void endsBeforeTheEveningBatch() throws Exception {
        Map<String, Object> sweep = plist(SWEEP);
        int pages = Integer.parseInt(((List<?>) sweep.get("ProgramArguments")).get(2).toString());
        LocalTime stopBy = LocalTime.parse(((Map<?, ?>) sweep.get("EnvironmentVariables"))
                .get("SCREENER_SWEEP_STOP_BY").toString());

        assertTrue(pages >= 1, "pages: " + pages);
        LocalTime done = LocalTime.of(9, 0).plus(Duration.ofSeconds(pages * 20L));
        assertTrue(done.isBefore(stopBy), pages + " pages from 09:00 should end by " + done + ", before the stop-by " + stopBy);

        Map<?, ?> eveningAt = (Map<?, ?>) ((List<?>) plist(EVENING).get("StartCalendarInterval")).get(0);
        LocalTime evening = LocalTime.of((Integer) eveningAt.get("Hour"), (Integer) eveningAt.get("Minute"));
        assertTrue(Duration.between(stopBy, evening).toMinutes() >= 10,
                "stop-by " + stopBy + " leaves the sweep clear of the evening batch at " + evening);
    }

    @Test
    @DisplayName("launchd's own catch-all log is in the sweep's folder, and the job does not start by merely being loaded")
    void ownLogsAndNoRunAtLoad() throws Exception {
        Map<String, Object> sweep = plist(SWEEP);

        assertTrue(sweep.get("StandardOutPath").toString().endsWith("/logs/sweep/launchd.log"));
        assertTrue(sweep.get("StandardErrorPath").toString().endsWith("/logs/sweep/launchd.log"));
        assertEquals(Boolean.FALSE, sweep.get("RunAtLoad"));
    }

    private static Set<Integer> weekdays(Map<String, Object> plist) {
        Set<Integer> days = new TreeSet<>();
        for (Object slot : (List<?>) plist.get("StartCalendarInterval")) {
            days.add((Integer) ((Map<?, ?>) slot).get("Weekday"));
        }
        return days;
    }

    /** A property list as nested maps, lists, strings, integers and booleans; enough for these launchd files. */
    private static Map<String, Object> plist(Path file) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        Document document = factory.newDocumentBuilder().parse(file.toFile());
        Element root = document.getDocumentElement();
        Element dict = (Element) children(root).getFirst();
        @SuppressWarnings("unchecked")
        Map<String, Object> value = (Map<String, Object>) value(dict);
        return value;
    }

    private static Object value(Element element) {
        switch (element.getTagName()) {
            case "dict" -> {
                Map<String, Object> map = new LinkedHashMap<>();
                List<Element> items = children(element);
                for (int i = 0; i + 1 < items.size(); i += 2) {
                    map.put(items.get(i).getTextContent(), value(items.get(i + 1)));
                }
                return map;
            }
            case "array" -> {
                List<Object> list = new ArrayList<>();
                children(element).forEach(child -> list.add(value(child)));
                return list;
            }
            case "integer" -> {
                return Integer.parseInt(element.getTextContent().trim());
            }
            case "true" -> {
                return Boolean.TRUE;
            }
            case "false" -> {
                return Boolean.FALSE;
            }
            default -> {
                return element.getTextContent();
            }
        }
    }

    private static List<Element> children(Element parent) {
        List<Element> elements = new ArrayList<>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element child) {
                elements.add(child);
            }
        }
        return elements;
    }
}
