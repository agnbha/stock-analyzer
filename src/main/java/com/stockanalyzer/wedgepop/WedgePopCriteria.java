package com.stockanalyzer.wedgepop;

/**
 * The thresholds of the Wedge Pop reading ({@link WedgePopAnalyzer}). Oliver Kell's description of the pattern names its
 * parts - a sharp drop away from the 10- and 20-day moving averages, a snap back and a consolidation under them while
 * they tighten, a pivot, and a break through it on a strong bar with more volume - but gives no numbers. These are this
 * project's; docs/WEDGEPOP.md says which part of the description each one stands for.
 *
 * @param lowWindow          sessions back from the latest bar within which the wedge's low is looked for
 * @param minRetreat         sessions there must be since the low: a rally to the averages and a few days to retreat
 * @param priorWindow        sessions before the low within which the high the decline began from is looked for
 * @param minDeclinePct      how far the low must be under that high, in percent: a selloff, not a wobble
 * @param maxEmaSpreadPct    how far apart the 10- and 20-day EMAs may be at the end of the wedge, in percent
 * @param spreadShrink       and their gap then must be at most this fraction of their widest around the low: they tighten
 * @param pivotOverEmaPct    the pivot may stand at most this far above the higher EMA, in percent: it formed against them
 * @param maxDepthPct        the wedge, from its low to its pivot, at most this deep, in percent: a tight range
 * @param dryUpVolumeRatio   the wedge's average volume, from the day after its low to its last day, at most this many
 *                           times the 50-day average before the low: volume dries up while it consolidates
 * @param popVolumeRatio     the pop's volume against the 50-day average: "increased volume"
 * @param popClosePosition   where in the day's range the pop closes, 0 the low and 1 the high: "a strong price bar"
 * @param recentPopSessions  a pop is recent for this many sessions, and can be bought in them
 * @param recentSellSessions a sell signal is shown for this many sessions
 * @param nearPivotPct       a wedge is near its pivot when the close is at most this far under it, in percent
 * @param buyRangePct        a pop can be bought up to this far above its pivot, in percent
 */
public record WedgePopCriteria(int lowWindow, int minRetreat, int priorWindow, double minDeclinePct,
                               double maxEmaSpreadPct, double spreadShrink, double pivotOverEmaPct,
                               double maxDepthPct, double dryUpVolumeRatio, double popVolumeRatio, double popClosePosition,
                               int recentPopSessions, int recentSellSessions, double nearPivotPct,
                               double buyRangePct) {

    public static WedgePopCriteria defaults() {
        return new WedgePopCriteria(30, 2, 60, 15, 3, 0.6, 5, 25, 1.0, 1.4, 0.5, 10, 5, 5, 5);
    }
}
