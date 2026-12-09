package com.stockanalyzer.wedgepop;

import com.stockanalyzer.canslim.DailyBar;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Oliver Kell's Wedge Pop read from made-up bars ({@link WedgeBars}): the stages, and what ends a pop. */
class WedgePopAnalyzerTest {

    private final WedgePopAnalyzer analyzer = new WedgePopAnalyzer(WedgePopCriteria.defaults());

    private WedgePopReading read(WedgeBars bars) {
        return analyzer.read(bars.build());
    }

    @Test
    @DisplayName("a wedge under the averages, its close just under the pivot, is near the pivot")
    void nearPivot() {
        WedgeBars bars = WedgeBars.wedge();
        WedgePopReading reading = read(bars);

        assertEquals(WedgePopSignal.NEAR_PIVOT, reading.signal(), reading.reason());
        assertTrue(reading.pops().isEmpty());
        assertNull(reading.pop());
        WedgePopReading.Wedge wedge = reading.forming();
        assertEquals(bars.dateOf(114), wedge.lowDate(), "the bottom of the drop");
        assertEquals(80 * 0.995, wedge.low(), 1e-9);
        assertEquals(87 * 1.005, wedge.pivot(), 1e-9, "the highest high since the low: the snap back");
        assertEquals(100.5 * 1.005, wedge.expectedTop(), 1e-9, "the high the decline began from");
        assertTrue(reading.reason().contains("under the pivot"), reading.reason());
    }

    @Test
    @DisplayName("a wedge whose close has fallen further under the pivot than a setup is, is a pullback, still drawn as a wedge")
    void pullback() {
        WedgePopReading reading = read(WedgeBars.wedge().add(82, 1000));

        assertEquals(WedgePopSignal.PULLBACK, reading.signal(), reading.reason());
        assertTrue(reading.reason().startsWith("pulled back 6.2% under the pivot 87.43 within a wedge off the low of "),
                reading.reason());
        assertNotNull(reading.forming(), "its wedge is kept for the chart");
        assertEquals(87 * 1.005, reading.forming().pivot(), 1e-9);
        assertEquals(WedgePopSignal.NEAR_PIVOT, read(WedgeBars.wedge().add(84, 1000)).signal(),
                "4.0% under is still near the pivot");
        assertEquals(WedgePopSignal.NONE, read(WedgeBars.wedge(1500).add(82, 1000)).signal(), "no dry-up, no wedge");
    }

    @Test
    @DisplayName("volume dries up in the wedge: the sessions since the low trade under the 50 before it, and the reason says how much")
    void volumeDriesUp() {
        WedgePopReading reading = read(WedgeBars.wedge(600));

        assertEquals(WedgePopSignal.NEAR_PIVOT, reading.signal(), reading.reason());
        assertTrue(reading.reason().contains("on 0.60x the volume before the low"), reading.reason());
    }

    @Test
    @DisplayName("a wedge trading more than the sessions before its low is no wedge, and a close over its pivot is no pop")
    void noDryUpNoWedge() {
        WedgePopReading busy = read(WedgeBars.wedge(1500));
        assertEquals(WedgePopSignal.NONE, busy.signal(), busy.reason());
        assertNull(busy.forming());

        WedgePopReading popped = read(WedgeBars.wedge(1500).add(90, 6000));
        assertTrue(popped.pops().isEmpty(), "no wedge to pop out of");
        assertEquals(WedgePopSignal.NONE, popped.signal(), popped.reason());

        WedgePopReading quiet = read(WedgeBars.wedge(600).add(90, 6000));
        assertEquals(WedgePopSignal.BUY_RANGE, quiet.signal(), "the same pop out of a quiet wedge: " + quiet.reason());
    }

    @Test
    @DisplayName("the pop: a close over the pivot and both averages, on a strong bar and heavy volume, is in the buy range")
    void pop() {
        WedgeBars bars = WedgeBars.wedge().pop();
        WedgePopReading reading = read(bars);

        assertEquals(WedgePopSignal.BUY_RANGE, reading.signal(), reading.reason());
        assertTrue(reading.recentPop());
        WedgePop pop = reading.pop();
        assertEquals(bars.dateOf(134), pop.popDate());
        assertEquals(87 * 1.005, pop.pivot(), 1e-9);
        assertEquals(90, pop.popClose(), 1e-9);
        assertEquals(85.5 * 0.995, pop.stop(), 1e-9, "the pop day's low: it opened at the wedge's last close");
        assertEquals(3.0, pop.volumeRatio(), 1e-9);
        assertFalse(pop.gap(), "it opened at the close before");
        assertNull(pop.end());
        assertNull(reading.forming(), "a wedge that has popped is no longer forming");
        assertEquals(List.of(pop), reading.pops());
    }

    @Test
    @DisplayName("a close over the pivot on ordinary volume is not a pop: the wedge carries on, with that day's high its pivot")
    void noVolumeNoPop() {
        WedgePopReading reading = read(WedgeBars.wedge(800).add(90, 1200)); // a quiet wedge: the 1,200 keeps it under the volume before the low

        assertTrue(reading.pops().isEmpty());
        assertEquals(WedgePopSignal.NEAR_PIVOT, reading.signal());
        assertEquals(90 * 1.005, reading.forming().pivot(), 1e-9);
    }

    @Test
    @DisplayName("a pop that opened above the day before's high is a gap up")
    void gapUp() {
        WedgeBars bars = WedgeBars.wedge();
        List<DailyBar> withGap = new ArrayList<>(bars.build());
        withGap.add(new DailyBar(bars.dateOf(134), 88.5, 90.4, 88.4, 90, 3000));

        assertTrue(analyzer.read(withGap).pop().gap());
    }

    @Test
    @DisplayName("past the buy range, the pop is still on")
    void inTrend() {
        WedgePopReading reading = read(WedgeBars.wedge().pop().trend(95, 3));

        assertEquals(WedgePopSignal.IN_TREND, reading.signal(), reading.reason());
        assertTrue(reading.reason().contains("past the 5% buy range"), reading.reason());
    }

    @Test
    @DisplayName("a close under the pop day's low is a failed pop, and a sell")
    void failed() {
        WedgeBars bars = WedgeBars.wedge().pop().close(85);
        WedgePopReading reading = read(bars);

        assertEquals(WedgePopSignal.SELL_FAILED, reading.signal(), reading.reason());
        assertEquals(WedgePop.End.FAILED, reading.pop().end());
        assertEquals(bars.dateOf(135), reading.pop().endDate());
        assertTrue(reading.recentPop());
    }

    @Test
    @DisplayName("a close under both averages after the pop, above its low, is a wedge drop")
    void wedgeDrop() {
        WedgePopReading reading = read(WedgeBars.wedge().pop().trend(96, 8).trend(88, 2));

        assertEquals(WedgePopSignal.SELL_WEDGE_DROP, reading.signal(), reading.reason());
        assertEquals(WedgePop.End.WEDGE_DROP, reading.pop().end());
    }

    @Test
    @DisplayName("trading up to the high the decline began from is the expected top, and a sell")
    void expectedTop() {
        WedgePopReading reading = read(WedgeBars.wedge().pop().trend(101, 8));

        assertEquals(WedgePopSignal.SELL_TOP, reading.signal(), reading.reason());
        assertEquals(WedgePop.End.TOP, reading.pop().end());
        assertTrue(reading.reason().contains("expected top 101.00"), reading.reason());
    }

    @Test
    @DisplayName("a sell is shown for five sessions; after it the pop is still counted as recent until its ten are up")
    void sellAgesOut() {
        WedgeBars bars = WedgeBars.wedge().pop().close(85);
        for (int i = 0; i < 5; i++) {
            bars.close(i % 2 == 0 ? 84 : 85);
        }
        WedgePopReading ended = read(bars);
        assertEquals(WedgePopSignal.POP_ENDED, ended.signal(), ended.reason());
        assertTrue(ended.recentPop());

        for (int i = 0; i < 4; i++) {
            bars.close(i % 2 == 0 ? 84 : 85);
        }
        WedgePopReading later = read(bars);
        assertFalse(later.recentPop(), "ten sessions after the pop");
        assertEquals(1, later.pops().size(), "the pop is still in the history");
    }

    @Test
    @DisplayName("no drop, no wedge: a stock that only drifts has nothing to show")
    void nothing() {
        WedgeBars bars = new WedgeBars();
        for (int i = 0; i < 150; i++) {
            bars.close(100 + (i % 3));
        }
        WedgePopReading reading = read(bars);

        assertEquals(WedgePopSignal.NONE, reading.signal());
        assertTrue(reading.pops().isEmpty());
        assertEquals("", reading.reason());
    }

    @Test
    @DisplayName("too few bars to read: null")
    void tooFewBars() {
        WedgeBars bars = new WedgeBars();
        for (int i = 0; i < 60; i++) {
            bars.close(100);
        }
        assertNull(analyzer.read(bars.build()));
    }

    @Test
    @DisplayName("the averages start from the first close and follow every bar")
    void ema() {
        double[] ema = WedgePopAnalyzer.ema(new WedgeBars().close(10).close(21).close(10).build(), 10);
        assertEquals(10, ema[0], 1e-12);
        assertEquals(12, ema[1], 1e-12);
        assertEquals(12 * 9.0 / 11 + 10 * 2.0 / 11, ema[2], 1e-12);
        assertNotNull(read(WedgeBars.wedge()));
    }
}
