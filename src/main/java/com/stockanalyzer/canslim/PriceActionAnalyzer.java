package com.stockanalyzer.canslim;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Turns a stock's daily bars into the readings the CAN SLIM rules need: where
 * it is against its averages and its high, whether it is building a base, and
 * whether it has broken out of one.
 *
 * <p><b>Bases.</b> A base is found the way a chart reader finds one: the highest
 * high that nothing since has exceeded, at least {@code minBaseSessions} old,
 * is the pivot; the deepest low since it is the base's depth. A base deeper than
 * {@code maxBaseDepthPct}, or one that did not follow a real advance, is not a
 * base. This recognises flat bases, cups and saucers by their common shape - a
 * consolidation under a resistance level after a run-up - without trying to
 * classify the pattern, which is where chart-pattern code usually goes wrong.
 *
 * <p><b>Patterns.</b> The base found is then named, because one shape moves the pivot. A base no deeper than
 * {@code flatBaseMaxDepthPct} is a <i>flat base</i>. A deeper one shaped like a W is a <i>double bottom</i>: its
 * lowest low (the second) at or just under an earlier one (the first), at least {@code doubleBottomMinLegSessions}
 * apart, with a middle peak between them that wins back a good part of the fall from the base's high. O'Neil's buy
 * point for a double bottom is that middle peak, not the base's high, so that is its pivot. The second low must have
 * held for {@code doubleBottomMinRightSessions}, and a W the stock has already run more than {@code buyRangePct} past
 * is spent. A base that is not a W but whose right side came back near its high and then pulled back a little, in the
 * upper half of the base on lighter volume, is a <i>cup with handle</i>: its pivot is the handle's high
 * ({@link #handleHigh}). Anything else is a <i>base</i> (a cup without a handle, a saucer, one without a name), its
 * pivot its high.
 *
 * <p><b>Breakouts</b> are a close through a base's pivot, from at or below it,
 * on volume at least {@code breakoutVolumeRatio} times the 50-day average.
 * The base is recomputed as of each session in the look-back, so a breakout is
 * judged against the pivot that stood on the day it happened.
 *
 * <p>A close through the pivot on <i>less</i> volume is no breakout, but it is remembered for the sessions a fresh
 * breakout would be ({@code buyWindowSessions}) as a {@link PriceAction.ClearedPivot}: once the stock trades above the
 * pivot the base is gone, and without this the stock would have no pivot and no mention until it made a new base.
 */
public final class PriceActionAnalyzer {

    private static final int RS_QUARTER = 63;
    private static final int RALLY_WINDOW = 126;
    private static final int FIFTY_DAY_BREAK_WINDOW = 5;
    private static final int EXHAUSTION_WINDOW = 3;
    private static final double MAX_UP_DOWN_RATIO = 99.0;

    private final CanSlimCriteria criteria;

    public PriceActionAnalyzer(CanSlimCriteria criteria) {
        this.criteria = criteria;
    }

    /** Null with fewer than two bars: there is nothing to compare. */
    public PriceAction analyze(List<DailyBar> bars) {
        if (bars.size() < 2) {
            return null;
        }
        int t = bars.size() - 1;
        DailyBar latest = bars.get(t);
        double close = latest.close();

        Double averageVolume50 = Bars.averageVolumeBefore(bars, t, 50);
        Double volumeRatio = averageVolume50 == null || averageVolume50 == 0
                ? null : latest.volume() / averageVolume50;
        double high52w = Bars.maxHigh(bars, t - 251, t);

        PriceAction.Breakout breakout = latestBreakout(bars);
        return new PriceAction(
                latest.date(),
                bars.size(),
                close,
                bars.get(t - 1).close(),
                Bars.sma(bars, t, 50),
                Bars.sma(bars, t, 200),
                averageVolume50,
                volumeRatio,
                dryUpRatio(bars),
                high52w,
                (high52w - close) / high52w * 100.0,
                upDownVolumeRatio(bars),
                weightedReturn(bars),
                advanceFromLow(bars),
                t >= CanSlimCriteria.CLIMAX_WINDOW
                        ? Bars.pctChange(bars.get(t - CanSlimCriteria.CLIMAX_WINDOW).close(), close) : null,
                baseAsOf(bars, t),
                breakout,
                latestClearedPivot(bars, breakout),
                fiftyDayBreak(bars),
                breakout != null && isExhaustionDay(bars, t - breakout.sessionsAgo()));
    }

    /**
     * The base standing on session {@code index}, judged from the highs before
     * it; null when the stock is not in a valid one.
     */
    PriceAction.Base baseAsOf(List<DailyBar> bars, int index) {
        if (index < criteria.minBaseSessions()) {
            return null;
        }
        // Walking left, each high that nothing since has exceeded is higher than
        // the last one found; the base's pivot is the highest of them whose
        // correction still fits the depth limit. Stopping at the first would
        // take a high from inside a flat base for its pivot.
        double laterHigh = Double.NEGATIVE_INFINITY;
        double lowSince = Double.POSITIVE_INFINITY;
        int pivotIndex = -1;
        double depth = 0;
        for (int i = index - 1; i >= Math.max(0, index - criteria.maxBaseSessions()); i--) {
            DailyBar bar = bars.get(i);
            lowSince = Math.min(lowSince, bar.low());
            if (bar.high() >= laterHigh && index - i >= criteria.minBaseSessions()) {
                double candidateDepth = (bar.high() - lowSince) / bar.high() * 100.0;
                if (candidateDepth > criteria.maxBaseDepthPct()) {
                    break;
                }
                pivotIndex = i;
                depth = candidateDepth;
            }
            laterHigh = Math.max(laterHigh, bar.high());
        }
        if (pivotIndex < 0) {
            return null;
        }
        double high = bars.get(pivotIndex).high();
        Double priorAdvance = null;
        int runUpStart = Math.max(0, pivotIndex - RS_QUARTER);
        if (pivotIndex - runUpStart >= 20) {
            priorAdvance = Bars.pctChange(Bars.minLow(bars, runUpStart, pivotIndex - 1), high);
            if (priorAdvance < criteria.minPriorAdvancePct()) {
                return null;
            }
        }
        if (depth <= criteria.flatBaseMaxDepthPct()) {
            return base(bars, index, pivotIndex, depth, priorAdvance, PriceAction.Pattern.FLAT_BASE, pivotIndex);
        }
        int middlePeak = middlePeak(bars, pivotIndex, index);
        if (middlePeak >= 0) {
            return base(bars, index, pivotIndex, depth, priorAdvance, PriceAction.Pattern.DOUBLE_BOTTOM, middlePeak);
        }
        int handleHigh = handleHigh(bars, pivotIndex, index);
        return handleHigh < 0
                ? base(bars, index, pivotIndex, depth, priorAdvance, PriceAction.Pattern.BASE, pivotIndex)
                : base(bars, index, pivotIndex, depth, priorAdvance, PriceAction.Pattern.CUP_WITH_HANDLE, handleHigh);
    }

    /**
     * The bar of a cup's handle high, in the base from {@code highIndex} (the cup's high) to the session before
     * {@code index}; -1 when the base has no handle. The cup's low is its lowest low (the first bar at it). The handle's
     * high is the highest high after the cup's low (the first bar at it), at most {@code handleMaxBelowHighPct} under the
     * cup's high: the right side came back near it. The handle is the bars after that high, {@code handleMinSessions}
     * to {@code handleMaxSessions} of them, pulling back no more than {@code handleMaxDepthPct} and staying in the upper
     * half of the cup, on volume drying up: the handle's average daily volume at most {@code handleDryUpVolumeRatio}
     * times the 50-day average up to its high (unchecked without 20 sessions of volume before it). The whole base must
     * be at least {@code cupMinSessions} long. A close over the handle's high makes
     * that bar the highest, with no handle after it: from then on the base's pivot is the cup's high again, and the
     * breakout is remembered by the base that stood the day it happened.
     */
    int handleHigh(List<DailyBar> bars, int highIndex, int index) {
        if (index - highIndex < criteria.cupMinSessions()) {
            return -1;
        }
        int cupLow = -1;
        for (int i = highIndex + 1; i < index; i++) {
            if (cupLow < 0 || bars.get(i).low() < bars.get(cupLow).low()) {
                cupLow = i;
            }
        }
        int handleHigh = -1;
        for (int i = cupLow + 1; i < index; i++) {
            if (handleHigh < 0 || bars.get(i).high() > bars.get(handleHigh).high()) {
                handleHigh = i;
            }
        }
        int handleSessions = index - 1 - handleHigh;
        if (handleHigh < 0 || handleSessions < criteria.handleMinSessions()
                || handleSessions > criteria.handleMaxSessions()) {
            return -1;
        }
        double cupHigh = bars.get(highIndex).high();
        double low = bars.get(cupLow).low();
        double handleTop = bars.get(handleHigh).high();
        double handleLow = Bars.minLow(bars, handleHigh + 1, index - 1);
        boolean nearTheHigh = handleTop >= cupHigh * (1 - criteria.handleMaxBelowHighPct() / 100.0);
        boolean shallow = (handleTop - handleLow) / handleTop * 100.0 <= criteria.handleMaxDepthPct();
        boolean upperHalf = handleLow >= (cupHigh + low) / 2;
        return nearTheHigh && shallow && upperHalf && handleTop <= cupHigh && dryingUp(bars, handleHigh, index)
                ? handleHigh : -1;
    }

    /** Whether the handle, the bars after {@code handleHigh} before {@code index}, trades on lighter volume. */
    private boolean dryingUp(List<DailyBar> bars, int handleHigh, int index) {
        Double before = Bars.averageVolumeBefore(bars, handleHigh + 1, 50);
        if (before == null || before == 0) {
            return true;
        }
        double sum = 0;
        for (int i = handleHigh + 1; i < index; i++) {
            sum += bars.get(i).volume();
        }
        return sum / (index - 1 - handleHigh) <= criteria.handleDryUpVolumeRatio() * before;
    }

    private static PriceAction.Base base(List<DailyBar> bars, int index, int highIndex, double depth,
                                        Double priorAdvance, PriceAction.Pattern pattern, int pivotIndex) {
        double pivot = bars.get(pivotIndex).high();
        return new PriceAction.Base(bars.get(pivotIndex).date(), pivot, index - highIndex, depth, priorAdvance,
                Bars.pctChange(pivot, bars.get(index).close()), pattern, bars.get(highIndex).date(),
                bars.get(highIndex).high());
    }

    /**
     * The bar of a double bottom's middle peak, in the base from {@code highIndex} (its high) to the session before
     * {@code index}; -1 when the base is not one. The second low is the base's lowest low, the latest bar at it. The
     * first is the lowest low before it, at least {@code doubleBottomMinLegSessions} earlier and no more than
     * {@code doubleBottomMaxLowGapPct} above it. The middle peak is the highest high between the two, under the base's
     * high and winning back at least {@code doubleBottomMinRecoveryPct} of the fall from it to the first low. The
     * second low must be at least {@code doubleBottomMinRightSessions} old, and no high since it more than
     * {@code buyRangePct} over the middle peak: a W the stock has run past is spent.
     */
    int middlePeak(List<DailyBar> bars, int highIndex, int index) {
        if (index - highIndex < criteria.doubleBottomMinSessions()) {
            return -1;
        }
        int second = -1;
        for (int i = highIndex + 1; i < index; i++) {
            if (second < 0 || bars.get(i).low() <= bars.get(second).low()) {
                second = i;
            }
        }
        int first = -1;
        for (int i = highIndex + 1; i <= second - criteria.doubleBottomMinLegSessions(); i++) {
            if (first < 0 || bars.get(i).low() < bars.get(first).low()) {
                first = i;
            }
        }
        if (first < 0 || index - second < criteria.doubleBottomMinRightSessions()) {
            return -1;
        }
        double high = bars.get(highIndex).high();
        double firstLow = bars.get(first).low();
        double secondLow = bars.get(second).low();
        if (Bars.pctChange(secondLow, firstLow) > criteria.doubleBottomMaxLowGapPct()) {
            return -1;
        }
        int peak = -1;
        for (int i = first + 1; i < second; i++) {
            if (peak < 0 || bars.get(i).high() > bars.get(peak).high()) {
                peak = i;
            }
        }
        if (peak < 0) {
            return -1;
        }
        double middle = bars.get(peak).high();
        boolean recovered = middle - firstLow >= (high - firstLow) * criteria.doubleBottomMinRecoveryPct() / 100.0;
        boolean spent = Bars.maxHigh(bars, second, index - 1) > middle * (1 + criteria.buyRangePct() / 100.0);
        return recovered && !spent && middle < high ? peak : -1;
    }

    private PriceAction.Breakout latestBreakout(List<DailyBar> bars) {
        int t = bars.size() - 1;
        for (int b = t; b >= Math.max(1, t - criteria.breakoutLookbackSessions()); b--) {
            PriceAction.Base base = baseAsOf(bars, b);
            if (base == null) {
                continue;
            }
            double pivot = base.pivot();
            Double ratio = crossingVolumeRatio(bars, b, pivot);
            if (ratio == null) {
                continue;
            }
            if (ratio >= criteria.breakoutVolumeRatio()) {
                return new PriceAction.Breakout(bars.get(b).date(), pivot, ratio, t - b,
                        Bars.pctChange(pivot, bars.get(t).close()),
                        Bars.pctChange(pivot, Bars.maxHigh(bars, b, t)), base.pattern());
            }
        }
        return null;
    }

    /**
     * The latest close through a pivot on volume under the breakout bar, within the buy window, by a stock still above
     * that pivot; null when there is none, or when a breakout came on or after it (that is the better reading).
     */
    private PriceAction.ClearedPivot latestClearedPivot(List<DailyBar> bars, PriceAction.Breakout breakout) {
        int t = bars.size() - 1;
        for (int b = t; b >= Math.max(1, t - criteria.buyWindowSessions()); b--) {
            if (breakout != null && t - breakout.sessionsAgo() >= b) {
                return null;
            }
            PriceAction.Base base = baseAsOf(bars, b);
            if (base == null) {
                continue;
            }
            Double ratio = crossingVolumeRatio(bars, b, base.pivot());
            double above = Bars.pctChange(base.pivot(), bars.get(t).close());
            if (ratio != null && ratio < criteria.breakoutVolumeRatio() && above > 0) {
                return new PriceAction.ClearedPivot(bars.get(b).date(), base.pivot(), ratio, t - b, above);
            }
        }
        return null;
    }

    /**
     * The volume of session {@code b} over the 50-day average before it, when that session closed through
     * {@code pivot} from at or below it; null when it did not, or there is no average to measure the volume by.
     */
    private static Double crossingVolumeRatio(List<DailyBar> bars, int b, double pivot) {
        boolean crossed = bars.get(b).close() > pivot && bars.get(b - 1).close() <= pivot;
        Double average = Bars.averageVolumeBefore(bars, b, 50);
        if (!crossed || average == null || average == 0) {
            return null;
        }
        return bars.get(b).volume() / average;
    }

    /**
     * Every base worth drawing on a stock's chart, oldest first: the base standing on the day of each breakout from
     * one (the same rule {@link #analyze} uses for the latest), from the pivot's bar to the breakout day, and the base
     * the stock is in now, to its latest bar. Judged session by session with {@link #baseAsOf}, so a base here is a
     * base the scan would have called one on that day, and a pivot appears once: the base standing before it was
     * cleared. Not every day's snapshot is drawn: as the pivot gives way to a lower one, the snapshots overlap and
     * only the ones that led to a breakout, or stand today, mean anything. A base is known by its high, so a double
     * bottom's box, like any other, runs from the base's high, with the high its top; its pattern goes with it.
     */
    public List<BaseMark> basesIn(List<DailyBar> bars) {
        List<BaseMark> marks = new ArrayList<>();
        Set<LocalDate> seen = new HashSet<>();
        for (int b = 1; b < bars.size(); b++) {
            PriceAction.Base base = baseAsOf(bars, b);
            if (base == null || seen.contains(base.highDate())) {
                continue;
            }
            Double ratio = crossingVolumeRatio(bars, b, base.pivot());
            if (ratio != null && ratio >= criteria.breakoutVolumeRatio()) {
                seen.add(base.highDate());
                marks.add(mark(BaseMark.Kind.BREAKOUT, bars, b - base.sessions(), b, base));
            }
        }
        if (bars.size() >= 2) {
            int last = bars.size() - 1;
            PriceAction.Base now = baseAsOf(bars, last);
            if (now != null && !seen.contains(now.highDate())) {
                marks.add(mark(BaseMark.Kind.CURRENT, bars, last - now.sessions(), last, now));
            }
        }
        marks.sort(java.util.Comparator.comparing(BaseMark::pivotDate));
        return marks;
    }

    /** The box's bottom is the lowest low up to the session before its end: the depth {@link #baseAsOf} judged it by. */
    private static BaseMark mark(BaseMark.Kind kind, List<DailyBar> bars, int highIndex, int endIndex,
                                 PriceAction.Base base) {
        return new BaseMark(kind, bars.get(highIndex).date(), bars.get(endIndex).date(), base.high(),
                Bars.minLow(bars, highIndex, endIndex - 1), endIndex - highIndex + 1, base.pattern(),
                base.pivot());
    }

    /** A close below the 50-day average within the last few sessions, while still below it. */
    private static PriceAction.FiftyDayBreak fiftyDayBreak(List<DailyBar> bars) {
        int t = bars.size() - 1;
        Double sma = Bars.sma(bars, t, 50);
        if (sma == null || bars.get(t).close() >= sma) {
            return null;
        }
        for (int d = t; d >= Math.max(1, t - FIFTY_DAY_BREAK_WINDOW + 1); d--) {
            Double today = Bars.sma(bars, d, 50);
            Double yesterday = Bars.sma(bars, d - 1, 50);
            if (today == null || yesterday == null) {
                return null;
            }
            if (bars.get(d).close() < today && bars.get(d - 1).close() >= yesterday) {
                Double average = Bars.averageVolumeBefore(bars, d, 50);
                return new PriceAction.FiftyDayBreak(bars.get(d).date(),
                        average == null || average == 0 ? null : bars.get(d).volume() / average);
            }
        }
        return null;
    }

    /**
     * O'Neil's exhaustion signal: the largest one-day gain since the breakout,
     * on the heaviest volume since it, in the last few sessions.
     */
    private static boolean isExhaustionDay(List<DailyBar> bars, int breakoutIndex) {
        int t = bars.size() - 1;
        int biggestGain = -1;
        int heaviest = -1;
        for (int i = breakoutIndex + 1; i <= t; i++) {
            double gain = Bars.pctChange(bars.get(i - 1).close(), bars.get(i).close());
            if (biggestGain < 0 || gain > Bars.pctChange(bars.get(biggestGain - 1).close(),
                    bars.get(biggestGain).close())) {
                biggestGain = i;
            }
            if (heaviest < 0 || bars.get(i).volume() > bars.get(heaviest).volume()) {
                heaviest = i;
            }
        }
        return biggestGain > 0 && biggestGain == heaviest && biggestGain > t - EXHAUSTION_WINDOW
                && bars.get(biggestGain).close() > bars.get(biggestGain - 1).close();
    }

    private static Double dryUpRatio(List<DailyBar> bars) {
        int t = bars.size() - 1;
        if (bars.size() < 50) {
            return null;
        }
        double recent = 0;
        for (int i = t - 9; i <= t; i++) {
            recent += bars.get(i).volume();
        }
        double longer = 0;
        for (int i = t - 49; i <= t; i++) {
            longer += bars.get(i).volume();
        }
        return longer == 0 ? null : (recent / 10) / (longer / 50);
    }

    private static Double upDownVolumeRatio(List<DailyBar> bars) {
        int t = bars.size() - 1;
        double up = 0;
        double down = 0;
        for (int i = Math.max(1, t - 49); i <= t; i++) {
            double change = bars.get(i).close() - bars.get(i - 1).close();
            if (change > 0) {
                up += bars.get(i).volume();
            } else if (change < 0) {
                down += bars.get(i).volume();
            }
        }
        if (down == 0) {
            return up == 0 ? null : MAX_UP_DOWN_RATIO;
        }
        return Math.min(up / down, MAX_UP_DOWN_RATIO);
    }

    /**
     * IBD's relative-strength input: the last quarter's return counts double.
     * A younger stock (a recent listing, often exactly the kind CAN SLIM looks
     * for) is weighted over the quarters it has; less than one quarter is too
     * little to rank.
     */
    static Double weightedReturn(List<DailyBar> bars) {
        int t = bars.size() - 1;
        double close = bars.get(t).close();
        double[] weights = {0.4, 0.2, 0.2, 0.2};
        double weighted = 0;
        double weightUsed = 0;
        for (int q = 0; q < weights.length; q++) {
            int back = RS_QUARTER * (q + 1);
            if (t - back < 0) {
                break;
            }
            weighted += weights[q] * Bars.pctChange(bars.get(t - back).close(), close);
            weightUsed += weights[q];
        }
        return weightUsed == 0 ? null : weighted / weightUsed;
    }

    /** The biggest advance from a low to a later high inside the last six months. */
    private static Double advanceFromLow(List<DailyBar> bars) {
        int t = bars.size() - 1;
        int start = Math.max(0, t - RALLY_WINDOW + 1);
        double lowest = Double.POSITIVE_INFINITY;
        double best = 0;
        for (int i = start; i <= t; i++) {
            lowest = Math.min(lowest, bars.get(i).low());
            best = Math.max(best, Bars.pctChange(lowest, bars.get(i).high()));
        }
        return best;
    }
}
