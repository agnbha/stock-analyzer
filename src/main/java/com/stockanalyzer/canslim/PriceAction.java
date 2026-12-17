package com.stockanalyzer.canslim;

import java.time.LocalDate;

/**
 * Everything the price-based rules read about one stock, as of its latest bar.
 * Fields are null where there is not enough history to compute them.
 *
 * @param volumeRatio        latest volume over the 50-day average before it
 * @param dryUpRatio         10-day average volume over the 50-day: below 1 means volume is drying up in the base
 * @param pctFromHigh        how far the close sits below the 52-week (or available) high, as a positive %
 * @param upDownVolumeRatio  volume on up days over volume on down days, last 50 sessions
 * @param weightedReturn     the RS input: 40% on the last quarter, 20% on each of the three before
 * @param advanceFromLowPct  the largest advance off a low in the last six months - did it have a rally to end
 * @param gainOverClimaxWindowPct the gain over the last {@link CanSlimCriteria#CLIMAX_WINDOW} sessions
 * @param base               the consolidation the stock is in now, if it is in one
 * @param breakout           the latest breakout from a base, if one happened recently
 * @param clearedPivot       a recent close through a base's pivot on volume short of the breakout bar, if the stock is still above it
 * @param fiftyDayBreak      a recent close below the 50-day average, if the stock is still below it
 * @param exhaustionDay      the biggest one-day gain since the breakout came in the last few sessions on its heaviest volume
 */
public record PriceAction(
        LocalDate asOf,
        int sessions,
        double close,
        double previousClose,
        Double sma50,
        Double sma200,
        Double averageVolume50,
        Double volumeRatio,
        Double dryUpRatio,
        Double high52w,
        Double pctFromHigh,
        Double upDownVolumeRatio,
        Double weightedReturn,
        Double advanceFromLowPct,
        Double gainOverClimaxWindowPct,
        Base base,
        Breakout breakout,
        ClearedPivot clearedPivot,
        FiftyDayBreak fiftyDayBreak,
        boolean exhaustionDay) {

    /**
     * The shape of a base, as O'Neil names them. It decides the pivot: a double bottom's is the W's middle peak, a cup
     * with handle's the handle's high, every other base's its high.
     */
    public enum Pattern {
        /** No deeper than {@link CanSlimCriteria#flatBaseMaxDepthPct()}: a sideways base, the pivot its high. */
        FLAT_BASE("flat base"),
        /** A W: two lows, the second at or under the first, a middle peak between them that is the pivot. */
        DOUBLE_BOTTOM("double bottom"),
        /** A cup whose right side came back near its high, then a short, shallow pullback: the handle's high is the pivot. */
        CUP_WITH_HANDLE("cup with handle"),
        /** Any other base the rules accept: a cup, a saucer, a base without a name. The pivot is its high. */
        BASE("base");

        private final String label;

        Pattern(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /**
     * A consolidation under a pivot.
     *
     * @param pivotDate     the bar of the pivot
     * @param pivot         the price a breakout has to clear: the base's left-side high, a double bottom's middle peak, or a cup's handle high
     * @param sessions      how long the stock has stayed under the base's high
     * @param depthPct      the deepest correction from the base's high inside the base
     * @param priorAdvancePct the run-up into the base's high; null when history does not reach back that far
     * @param pctFromPivot  where the close sits relative to the pivot; negative is below
     * @param pattern       the base's shape
     * @param highDate      the bar of the base's high, where the base starts
     * @param high          the base's high: the pivot, except for a double bottom or a cup with handle
     */
    public record Base(LocalDate pivotDate, double pivot, int sessions, double depthPct,
                       Double priorAdvancePct, double pctFromPivot, Pattern pattern, LocalDate highDate, double high) {
    }

    /**
     * A close through a base's pivot on heavy volume.
     *
     * @param sessionsAgo   0 when it happened on the latest bar
     * @param pctFromPivot  where the latest close sits relative to that pivot
     * @param maxGainPct    the furthest the stock has run above the pivot since
     * @param pattern       the shape of the base it broke out of
     */
    public record Breakout(LocalDate date, double pivot, double volumeRatio, int sessionsAgo,
                           double pctFromPivot, double maxGainPct, Pattern pattern) {
    }

    /**
     * A close through a base's pivot on volume short of the breakout bar. It is not a breakout, so no buy, but the stock now
     * sits above the level it had stalled at. The base stands only until the stock trades above its pivot, so a stock
     * that cleared the pivot on light volume and kept rising is in no base and has no pivot of its own: this is what
     * remembers the one it cleared.
     *
     * @param date          the session it closed through the pivot
     * @param volumeRatio   that session's volume over its 50-day average, under the breakout bar
     * @param sessionsAgo   0 when it happened on the latest bar
     * @param pctFromPivot  where the latest close sits above that pivot
     */
    public record ClearedPivot(LocalDate date, double pivot, double volumeRatio, int sessionsAgo, double pctFromPivot) {
    }

    /** The session the stock closed below its 50-day average, and the volume it did it on. */
    public record FiftyDayBreak(LocalDate date, Double volumeRatio) {
    }
}
