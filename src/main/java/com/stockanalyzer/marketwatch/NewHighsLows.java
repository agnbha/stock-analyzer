package com.stockanalyzer.marketwatch;

import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * New highs and lows of one stock over a window of calendar months: a day's high above every high of the months before
 * it (from the same date that many months back, up to the day before), its low below every low of them. The months are
 * counted as Grafana counts its "Last 3 months": 18 Dec less 3 months is 18 Sep, and 31 May's is 28 Feb.
 */
public final class NewHighsLows {

    /** The windows the evening batch stores, in months: Market Watch's Last 3 months, Last 6 months and Last 1 year. */
    public static final List<Integer> WINDOW_MONTHS = List.of(3, 6, 12);

    /** A daily bar's date, high and low (either may be missing). */
    public record Bar(LocalDate date, Double high, Double low) {
    }

    /**
     * A day counted: whether its high and low are new, against the highest high and lowest low of the window before it
     * (null when the window holds no bar with one, which makes neither new).
     */
    public record Mark(LocalDate date, boolean newHigh, boolean newLow, Double windowHigh, Double windowLow,
                       Double high, Double low) {
    }

    private NewHighsLows() {
    }

    /**
     * Each day of {@code bars} (oldest first) that has the whole window behind it, its first bar on or before the
     * window's start, so a stock listed since is left out rather than making a new high every day.
     */
    public static List<Mark> marks(List<Bar> bars, int months) {
        List<Mark> marks = new ArrayList<>();
        if (bars.isEmpty()) {
            return marks;
        }
        LocalDate first = bars.getFirst().date();
        Deque<Integer> highs = new ArrayDeque<>();
        Deque<Integer> lows = new ArrayDeque<>();
        for (int day = 0; day < bars.size(); day++) {
            Bar bar = bars.get(day);
            LocalDate start = bar.date().minusMonths(months);
            if (day > 0) {
                Bar before = bars.get(day - 1);
                if (before.high() != null) {
                    while (!highs.isEmpty() && bars.get(highs.peekLast()).high() <= before.high()) {
                        highs.pollLast();
                    }
                    highs.addLast(day - 1);
                }
                if (before.low() != null) {
                    while (!lows.isEmpty() && bars.get(lows.peekLast()).low() >= before.low()) {
                        lows.pollLast();
                    }
                    lows.addLast(day - 1);
                }
            }
            while (!highs.isEmpty() && bars.get(highs.peekFirst()).date().isBefore(start)) {
                highs.pollFirst();
            }
            while (!lows.isEmpty() && bars.get(lows.peekFirst()).date().isBefore(start)) {
                lows.pollFirst();
            }
            if (first.isAfter(start)) {
                continue;
            }
            Double windowHigh = highs.isEmpty() ? null : bars.get(highs.peekFirst()).high();
            Double windowLow = lows.isEmpty() ? null : bars.get(lows.peekFirst()).low();
            boolean newHigh = bar.high() != null && windowHigh != null && bar.high() > windowHigh;
            boolean newLow = bar.low() != null && windowLow != null && bar.low() < windowLow;
            marks.add(new Mark(bar.date(), newHigh, newLow, windowHigh, windowLow, bar.high(), bar.low()));
        }
        return marks;
    }
}
