package com.stockanalyzer.marketwatch;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** New highs and lows over calendar months, on invented prices. */
class NewHighsLowsTest {

    private static List<NewHighsLows.Bar> daily(LocalDate from, double... highs) {
        List<NewHighsLows.Bar> bars = new ArrayList<>();
        for (int i = 0; i < highs.length; i++) {
            bars.add(new NewHighsLows.Bar(from.plusDays(i), highs[i], highs[i] - 10));
        }
        return bars;
    }

    @Test
    @DisplayName("a day counts once its first bar is on or before the window's start: the same date that many months back")
    void countedFromTheWindowsStart() {
        List<NewHighsLows.Bar> bars = daily(LocalDate.of(2026, 1, 10), new double[120]);
        List<NewHighsLows.Mark> marks = NewHighsLows.marks(bars, 3);
        assertEquals(LocalDate.of(2026, 4, 10), marks.getFirst().date(), "10 Jan is 10 Apr less 3 months");
        assertEquals(bars.size() - 90, marks.size(), "10 Jan to 10 Apr is 90 days");
    }

    @Test
    @DisplayName("months are counted as Grafana counts them: 31 May less 3 months is 28 Feb")
    void endOfMonth() {
        List<NewHighsLows.Bar> bars = new ArrayList<>();
        bars.add(new NewHighsLows.Bar(LocalDate.of(2026, 2, 27), 150.0, 140.0));
        bars.add(new NewHighsLows.Bar(LocalDate.of(2026, 2, 28), 120.0, 110.0));
        bars.add(new NewHighsLows.Bar(LocalDate.of(2026, 5, 29), 100.0, 90.0));
        bars.add(new NewHighsLows.Bar(LocalDate.of(2026, 5, 31), 130.0, 125.0));

        NewHighsLows.Mark last = NewHighsLows.marks(bars, 3).getLast();

        assertEquals(LocalDate.of(2026, 5, 31), last.date());
        assertEquals(120.0, last.windowHigh(), "28 Feb is in the window, 27 Feb is not");
        assertTrue(last.newHigh());
        assertEquals(90.0, last.windowLow());
        assertFalse(last.newLow());
    }

    @Test
    @DisplayName("a high equal to the window's best is not a new one; a stretch with no bars in the window makes neither")
    void equalAndEmpty() {
        List<NewHighsLows.Bar> bars = new ArrayList<>();
        bars.add(new NewHighsLows.Bar(LocalDate.of(2025, 1, 6), 100.0, 90.0));
        bars.add(new NewHighsLows.Bar(LocalDate.of(2025, 4, 6), 100.0, 90.0));
        bars.add(new NewHighsLows.Bar(LocalDate.of(2025, 9, 1), 200.0, 10.0));

        List<NewHighsLows.Mark> marks = NewHighsLows.marks(bars, 3);

        assertEquals(2, marks.size());
        assertFalse(marks.get(0).newHigh(), "equal, not above");
        assertFalse(marks.get(0).newLow());
        assertNull(marks.get(1).windowHigh(), "nothing traded in the three months before 1 Sep");
        assertFalse(marks.get(1).newHigh());
        assertFalse(marks.get(1).newLow());
    }

    @Test
    @DisplayName("matches a brute-force count over random prices, with gaps and missing highs")
    void bruteForce() {
        Random random = new Random(11);
        List<NewHighsLows.Bar> bars = new ArrayList<>();
        LocalDate day = LocalDate.of(2024, 11, 4);
        double price = 100;
        for (int i = 0; i < 700; i++) {
            day = day.plusDays(1 + (random.nextInt(10) == 0 ? random.nextInt(9) : 0));
            price *= 1 + (random.nextDouble() - 0.5) * 0.05;
            Double high = random.nextInt(40) == 0 ? null : Math.round(price * 1.01 * 100) / 100.0;
            Double low = random.nextInt(40) == 0 ? null : Math.round(price * 0.99 * 100) / 100.0;
            bars.add(new NewHighsLows.Bar(day, high, low));
        }
        for (int months : NewHighsLows.WINDOW_MONTHS) {
            List<NewHighsLows.Mark> expected = new ArrayList<>();
            for (NewHighsLows.Bar bar : bars) {
                LocalDate start = bar.date().minusMonths(months);
                if (bars.getFirst().date().isAfter(start)) {
                    continue;
                }
                List<NewHighsLows.Bar> window = bars.stream()
                        .filter(b -> !b.date().isBefore(start) && b.date().isBefore(bar.date())).toList();
                Double high = window.stream().map(NewHighsLows.Bar::high).filter(h -> h != null)
                        .max(Double::compare).orElse(null);
                Double low = window.stream().map(NewHighsLows.Bar::low).filter(l -> l != null)
                        .min(Double::compare).orElse(null);
                expected.add(new NewHighsLows.Mark(bar.date(),
                        bar.high() != null && high != null && bar.high() > high,
                        bar.low() != null && low != null && bar.low() < low, high, low, bar.high(), bar.low()));
            }
            assertEquals(expected, NewHighsLows.marks(bars, months), months + " months");
        }
    }
}
