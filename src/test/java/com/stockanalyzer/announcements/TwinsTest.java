package com.stockanalyzer.announcements;

import com.stockanalyzer.announcements.Twins.Filing;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Pairing BSE's copy of a filing with NSE's: the same company, near in time, each once. */
class TwinsTest {

    private static final long WINDOW = 30 * 60;
    private static final long NINE = 1_796_000_000L;

    private static long at(int minutes) {
        return NINE + minutes * 60L;
    }

    @Test
    @DisplayName("BSE's copy pairs with the same company's NSE filing within the window, either side of it")
    void pairs() {
        List<Filing> nse = List.of(new Filing("n1", "ACME", at(0)), new Filing("n2", "BOLT", at(60)));
        List<Filing> bse = List.of(new Filing("b1", "ACME", at(-3)), new Filing("b2", "BOLT", at(64)),
                new Filing("b3", "CRANE", at(0)), new Filing("b4", "ACME", at(45)));

        assertEquals(Map.of("b1", "n1", "b2", "n2"), Twins.pair(nse, bse, WINDOW),
                "CRANE filed with BSE alone; ACME's second BSE filing is 45 minutes after NSE's, too far");
    }

    @Test
    @DisplayName("two filings a company makes within the hour pair with their own twins, the nearest first")
    void nearestFirst() {
        List<Filing> nse = List.of(new Filing("n1", "ACME", at(0)), new Filing("n2", "ACME", at(20)));
        List<Filing> bse = List.of(new Filing("b2", "ACME", at(22)), new Filing("b1", "ACME", at(4)));

        assertEquals(Map.of("b1", "n1", "b2", "n2"), Twins.pair(nse, bse, WINDOW),
                "b1 is nearer n2 (16 minutes) than b2 is to n1 (22), but each takes its nearest: n1 at 4, n2 at 2");
    }

    @Test
    @DisplayName("each filing is paired once: a third copy stays its own")
    void once() {
        List<Filing> nse = List.of(new Filing("n1", "ACME", at(0)));
        List<Filing> bse = List.of(new Filing("b1", "ACME", at(2)), new Filing("b2", "ACME", at(5)));

        assertEquals(Map.of("b1", "n1"), Twins.pair(nse, bse, WINDOW));
    }
}
