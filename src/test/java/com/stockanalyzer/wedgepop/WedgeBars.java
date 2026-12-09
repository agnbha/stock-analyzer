package com.stockanalyzer.wedgepop;

import com.stockanalyzer.canslim.DailyBar;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Made-up daily bars shaped like a Wedge Pop, for the tests: a hundred quiet sessions around 100, a drop to 80, a snap
 * back and a consolidation around 86 under the moving averages, then whatever a test adds. Each bar opens at the close
 * before it and trades half a percent beyond its open and close; volume is 1,000 unless given.
 */
final class WedgeBars {

    static final LocalDate START = LocalDate.of(2026, 1, 1);

    private final List<DailyBar> bars = new ArrayList<>();

    /** Quiet, the drop, the snap back and the wedge: 134 bars, the last at index 133. */
    static WedgeBars wedge() {
        return wedge(1000);
    }

    /** The same, with the sessions after the low (the snap back and the wedge) trading {@code volume} a day. */
    static WedgeBars wedge(long volume) {
        WedgeBars b = new WedgeBars();
        for (int i = 0; i < 100; i++) {
            b.close(i % 2 == 0 ? 100 : 100.5);
        }
        b.trend(80, 15);
        b.volume = volume;
        b.trend(87, 4);
        for (int i = 0; i < 15; i++) {
            b.close(i % 2 == 0 ? 85.5 : 86.5);
        }
        b.volume = 1000;
        return b;
    }

    private long volume = 1000;

    /** One bar closing here, on ordinary volume. */
    WedgeBars close(double close) {
        return add(close, volume);
    }

    WedgeBars add(double close, long volume) {
        double open = bars.isEmpty() ? close : bars.getLast().close();
        bars.add(new DailyBar(START.plusDays(bars.size()), open, Math.max(open, close) * 1.005,
                Math.min(open, close) * 0.995, close, volume));
        return this;
    }

    /** Moves in a straight line to {@code close} over {@code sessions} bars. */
    WedgeBars trend(double close, int sessions) {
        double from = bars.getLast().close();
        for (int i = 1; i <= sessions; i++) {
            close(from + (close - from) * i / sessions);
        }
        return this;
    }

    /** The pop: a close of 90, over the wedge's pivot and both averages, on three times the volume. */
    WedgeBars pop() {
        return add(90, 3000);
    }

    List<DailyBar> build() {
        return List.copyOf(bars);
    }

    LocalDate dateOf(int index) {
        return START.plusDays(index);
    }
}
