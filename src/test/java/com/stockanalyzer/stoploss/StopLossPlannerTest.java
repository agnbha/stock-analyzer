package com.stockanalyzer.stoploss;

import com.stockanalyzer.canslim.DailyBar;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The stop for held shares, and what it rests on, from made-up daily bars. */
class StopLossPlannerTest {

    private final StopLossPlanner planner = new StopLossPlanner(StopLossCriteria.defaults());

    /** Made-up daily bars, a day apart from 1 Jan 2026. */
    private static final class Bars {
        private final List<DailyBar> bars = new ArrayList<>();
        private LocalDate date = LocalDate.of(2026, 1, 1);

        Bars add(double open, double high, double low, double close, long volume) {
            bars.add(new DailyBar(date, open, high, low, close, volume));
            date = date.plusDays(1);
            return this;
        }

        /** Sessions at 100, ranging 99 to 101: an ATR of 2, and every average at the close. */
        Bars flat(int sessions) {
            for (int i = 0; i < sessions; i++) {
                add(100, 101, 99, 100, 1000);
            }
            return this;
        }

        /** A session closing at {@code close}, a rupee either side. */
        Bars at(double... closes) {
            for (double close : closes) {
                add(close, close + 1, close - 1, close, 1000);
            }
            return this;
        }

        List<DailyBar> build() {
            return List.copyOf(bars);
        }
    }

    /** Flat for 40 sessions, then a dip and a rise in higher lows: swing lows at 100 (index 49) and 106 (index 56). */
    private static List<DailyBar> risingTrend() {
        return new Bars().flat(40).at(98, 96, 95, 97, 100, 103, 105, 104, 102, 101, 103, 106, 109, 111, 110, 108, 107, 109,
                112, 115, 117).build();
    }

    private static StopLossPlanner.Support support(StopLossPlanner.Plan plan, StopBasis basis) {
        return plan.supports().stream().filter(s -> s.basis() == basis).findFirst().orElseThrow(
                () -> new AssertionError("no " + basis + " in " + plan.supports()));
    }

    @Test
    @DisplayName("the highest support at least a day's swing under the close is the stop, a quarter of an ATR under it")
    void highestUsableSupport() {
        StopLossPlanner.Plan plan = planner.plan(risingTrend(), 0);

        assertEquals(117, plan.close(), 1e-9);
        assertEquals(3, plan.atr(), 1e-9, "a two-rupee range plus the gap from the close before");
        assertEquals(StopBasis.EMA_10, plan.basis());
        double ema = StopLossPlanner.ema(risingTrend(), 10);
        assertEquals(Math.floor((ema - 0.75) / 0.05) * 0.05, plan.stop(), 1e-9, "rounded down to the tick");
        assertTrue(plan.why().startsWith(String.format("the 10-day EMA at %.2f, the short-term trend", ema)), plan.why());
        assertTrue(plan.why().endsWith("the stop sits a quarter of a day's swing (ATR 3.00) under it"), plan.why());
        assertNull(plan.stopVsCostPct(), "no cost given");

        StopLossPlanner.Support last = support(plan, StopBasis.LAST_LOW);
        assertEquals("within a day's swing of the close", last.unusable(), "116 is under a day's swing of 117");
        assertEquals("more than 8% under the close", support(plan, StopBasis.SMA_50).unusable());
        for (int i = 1; i < plan.supports().size(); i++) {
            assertTrue(plan.supports().get(i - 1).stop() >= plan.supports().get(i).stop(), "highest stop first");
        }
    }

    @Test
    @DisplayName("a rising trend line through two swing lows that no close has broken, carried to the next session")
    void trendLine() {
        StopLossPlanner.Support line = support(planner.plan(risingTrend(), 0), StopBasis.TREND_LINE);

        assertEquals(100 + 6.0 / 7 * 12, line.level(), 1e-9, "from 100 at index 49 through 106 at 56, to index 61");
        assertEquals(109.50, line.stop(), 1e-9);
        assertTrue(line.usable());
        assertEquals("a rising trend line through the lows of 19 Feb (100.00) and 26 Feb (106.00), at 110.29 next session",
                line.detail());

        List<DailyBar> broken = new ArrayList<>(risingTrend());
        broken.addAll(new Bars().at(104, 118).build().stream()
                .map(b -> new DailyBar(b.date().plusDays(61), b.open(), b.high(), b.low(), b.close(), b.volume()))
                .toList());
        assertTrue(planner.plan(broken, 0).supports().stream()
                        .noneMatch(s -> s.basis() == StopBasis.TREND_LINE && s.detail().contains("26 Feb (106.00)")),
                "a close at 104 broke that line");
    }

    @Test
    @DisplayName("the key candle is the heaviest-volume up day of the last ten sessions, only on well over the average volume")
    void keyCandle() {
        List<DailyBar> bars = new Bars().flat(60).add(100, 106, 99.5, 105.5, 5000)
                .add(105.5, 106.5, 104.5, 105.5, 900).add(105.5, 106.5, 104.5, 105.5, 900).build();
        StopLossPlanner.Support key = support(planner.plan(bars, 0), StopBasis.KEY_CANDLE_LOW);

        assertEquals(99.5, key.level(), 1e-9);
        assertEquals("the low of 2 Mar's candle, 99.50: the heaviest-volume up day of the last 10 sessions, on 5.0x the "
                + "average volume", key.detail());

        assertTrue(planner.plan(risingTrend(), 0).supports().stream().noneMatch(s -> s.basis() == StopBasis.KEY_CANDLE_LOW),
                "every session trades the same: no key candle");
    }

    @Test
    @DisplayName("with no support between a day's swing and 8% under the close, the stop caps the loss at 8%")
    void lossCap() {
        StopLossPlanner.Plan plan = planner.plan(new Bars().flat(80).build(), 0);

        assertEquals(StopBasis.MAX_RISK, plan.basis());
        assertEquals(92.00, plan.stop(), 1e-9);
        assertTrue(plan.supports().stream().noneMatch(s -> s.basis() == StopBasis.EMA_10 || s.basis() == StopBasis.SMA_50),
                "averages at the close are no support under it");
        assertEquals("no support between a day's swing (ATR 2.00) and 8% under the close (the nearest, the swing low at "
                + "99.00, is within a day's swing of the close); the stop caps the loss at 8% under the close 100.00",
                plan.why());
    }

    @Test
    @DisplayName("a 5% gain or more keeps half of it, if that is a day's swing under the close")
    void keepsHalfTheGain() {
        StopLossPlanner.Plan plan = planner.plan(new Bars().flat(80).build(), 90);

        assertEquals(StopBasis.PROFIT_LOCK, plan.basis());
        assertEquals(95.00, plan.stop(), 1e-9);
        assertEquals(5.56, plan.stopVsCostPct(), 0.01);
        assertEquals("keeps 50% of the 11.1% gain over your average cost 90.00 (the chart's own stop, the loss cap at "
                + "92.00, would give more of it back)", plan.why());
    }

    @Test
    @DisplayName("a smaller gain is kept by a stop at the cost")
    void breakeven() {
        StopLossPlanner.Plan plan = planner.plan(new Bars().flat(80).build(), 97);

        assertEquals(StopBasis.BREAKEVEN, plan.basis());
        assertEquals(97.00, plan.stop(), 1e-9);
        assertEquals(0, plan.stopVsCostPct(), 1e-9);
        assertTrue(plan.why().startsWith("your average cost 97.00, so the 3.1% gain is not turned into a loss"), plan.why());

        assertEquals(97.05, planner.plan(new Bars().flat(80).build(), 97.01).stop(), 1e-9, "the cost rounded up to the tick");
    }

    @Test
    @DisplayName("a gain within a day's swing cannot be kept: the chart's stop stands, and the reason says it gives it back")
    void gainTooSmallToKeep() {
        StopLossPlanner.Plan plan = planner.plan(new Bars().flat(80).build(), 99);

        assertEquals(StopBasis.MAX_RISK, plan.basis());
        assertEquals(92.00, plan.stop(), 1e-9);
        assertTrue(plan.why().endsWith("the 1.0% gain is within a day's swing of your cost 99.00, too close to keep "
                + "without a normal day selling it, so this stop gives it back"), plan.why());
    }

    @Test
    @DisplayName("a trailing stop over the cost floors stays: they only ever raise a stop")
    void trailingStopKept() {
        StopLossPlanner.Plan withCost = planner.plan(risingTrend(), 60);
        StopLossPlanner.Plan without = planner.plan(risingTrend(), 0);

        assertEquals(StopBasis.EMA_10, withCost.basis());
        assertEquals(without.stop(), withCost.stop(), 1e-9);
        assertEquals(without.why(), withCost.why());
        assertTrue(withCost.stopVsCostPct() > 80);
    }

    @Test
    @DisplayName("shares at a loss get the chart's stop; the floors are for a gain")
    void atALoss() {
        StopLossPlanner.Plan plan = planner.plan(risingTrend(), 130);

        assertEquals(StopBasis.EMA_10, plan.basis());
        assertTrue(plan.stopVsCostPct() < 0);
        assertFalse(plan.why().contains("cost"), plan.why());
    }

    @Test
    @DisplayName("with too few bars for an ATR a day's swing is taken as 2% of the close, and the averages are left out")
    void fewBars() {
        StopLossPlanner.Plan plan = planner.plan(new Bars().flat(5).build(), 0);

        assertNull(plan.atr());
        assertEquals(StopBasis.MAX_RISK, plan.basis());
        assertEquals(List.of(StopBasis.SWING_LOW), plan.supports().stream().map(StopLossPlanner.Support::basis).toList(),
                "the last candle's low is the same level, listed once");
        assertTrue(plan.why().contains("a day's swing (2% of the close, too few bars for an ATR)"), plan.why());
    }
}
