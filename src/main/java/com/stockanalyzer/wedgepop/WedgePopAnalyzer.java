package com.stockanalyzer.wedgepop;

import com.stockanalyzer.canslim.DailyBar;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Reads Oliver Kell's Wedge Pop from a stock's daily bars (TraderLion, "Wedge Pop: The Money Pattern").
 *
 * <ol>
 *   <li><b>The drop.</b> A low at least {@code minDeclinePct} under the high of the sessions before it, closing under
 *       the 20-day EMA: the selloff, or the Reversal Extension, that the bottom comes out of.</li>
 *   <li><b>The wedge.</b> Since the low, a few sessions of price "between the lows and the moving averages, retesting
 *       both": the 10- and 20-day EMAs have tightened (close together, and much closer than around the low), the highest
 *       high since the low - the pivot - stands against them rather than far above, the range is tight, and volume
 *       has dried up: the sessions since the low trade no more than the 50 before it did, on average.</li>
 *   <li><b>A pullback</b> is a wedge whose close has fallen further under the pivot than {@code nearPivotPct}: still a
 *       wedge, but no pop is near until it climbs back.</li>
 *   <li><b>The pop.</b> The first close above the pivot that is also above both EMAs, on a strong bar (closing in the
 *       upper part of its range) with volume well over its 50-day average. A gap up is noted: "most Wedge Pops that lead
 *       to new, powerful trends start with gaps".</li>
 *   <li><b>After it.</b> A close under the pop day's low is a failed pop ("if it fails, cut losses quickly"); a close
 *       under both EMAs is a Wedge Drop, the trend broken; trading up to the high the decline began from is the expected
 *       top. The first of these ends the pop, and a new wedge can form after it.</li>
 * </ol>
 *
 * The EMAs start from the first bar's close and run over every bar given, so the chart, which works them out the same
 * way from the same bars, draws the lines the reading used.
 */
public final class WedgePopAnalyzer {

    static final int FAST = 10;
    static final int SLOW = 20;
    static final int VOLUME_AVERAGE = 50;
    /** Bars before the first pop can be read: the EMAs need time to settle, and the volume average its 50 sessions. */
    static final int WARMUP = 60;

    private final WedgePopCriteria criteria;

    public WedgePopAnalyzer(WedgePopCriteria criteria) {
        this.criteria = criteria;
    }

    /** The exponential moving average of the closes, starting from the first close. */
    static double[] ema(List<DailyBar> bars, int length) {
        double[] out = new double[bars.size()];
        if (bars.isEmpty()) {
            return out;
        }
        double k = 2.0 / (length + 1);
        double value = bars.getFirst().close();
        out[0] = value;
        for (int i = 1; i < bars.size(); i++) {
            value = bars.get(i).close() * k + value * (1 - k);
            out[i] = value;
        }
        return out;
    }

    /**
     * A wedge ending on a bar: indexes of its low, its pivot and the high the decline began from, and its volume since
     * the low against the 50-day average before it.
     */
    private record Shape(int low, int pivotAt, int top, double dryUp) {
    }

    /** A pop found, by index; {@code end} is -1 while it lasts. */
    private record Found(Shape shape, int pop, int end, WedgePop.End how) {
    }

    /** The reading as of the last bar, or null with too few bars to read one. */
    public WedgePopReading read(List<DailyBar> bars) {
        int n = bars.size();
        if (n <= WARMUP) {
            return null;
        }
        double[] fast = ema(bars, FAST);
        double[] slow = ema(bars, SLOW);

        List<Found> found = new ArrayList<>();
        int t = WARMUP;
        while (t < n) {
            Shape shape = wedge(bars, fast, slow, t - 1);
            if (shape != null && pops(bars, fast, slow, t, shape)) {
                Found pop = follow(bars, fast, slow, t, shape);
                found.add(pop);
                if (pop.end() < 0) {
                    break;
                }
                t = pop.end() + 1;
                continue;
            }
            t++;
        }

        int last = n - 1;
        DailyBar latest = bars.get(last);
        List<WedgePop> pops = found.stream().map(f -> pop(bars, f)).toList();
        Found lastPop = found.isEmpty() ? null : found.getLast();
        Shape now = wedge(bars, fast, slow, last);
        if (now != null && lastPop != null && (lastPop.end() < 0 || lastPop.end() >= now.low())) {
            now = null; // the stock is still in, or only just out of, a pop that began after this low
        }
        WedgePopReading.Wedge forming = now == null ? null : new WedgePopReading.Wedge(
                bars.get(now.low()).date(), bars.get(now.low()).low(), bars.get(now.pivotAt()).date(),
                bars.get(now.pivotAt()).high(), bars.get(now.top()).date(), bars.get(now.top()).high());
        Found recent = lastPop != null && last - lastPop.pop() < criteria.recentPopSessions() ? lastPop : null;

        WedgePopSignal signal = WedgePopSignal.NONE;
        Found about = null;
        String reason = "";
        double close = latest.close();
        if (lastPop != null && lastPop.end() >= 0 && last - lastPop.end() < criteria.recentSellSessions()) {
            about = lastPop;
            WedgePop p = pop(bars, lastPop);
            DailyBar endBar = bars.get(lastPop.end());
            switch (lastPop.how()) {
                case FAILED -> {
                    signal = WedgePopSignal.SELL_FAILED;
                    reason = String.format(Locale.ROOT, "the pop failed: closed %.2f on %s, under the pop day's low "
                            + "%.2f", endBar.close(), endBar.date(), p.stop());
                }
                case WEDGE_DROP -> {
                    signal = WedgePopSignal.SELL_WEDGE_DROP;
                    reason = String.format(Locale.ROOT, "wedge drop: closed %.2f on %s, under both the 10-day EMA "
                            + "%.2f and the 20-day %.2f", endBar.close(), endBar.date(), fast[lastPop.end()],
                            slow[lastPop.end()]);
                }
                case TOP -> {
                    signal = WedgePopSignal.SELL_TOP;
                    reason = String.format(Locale.ROOT, "reached the expected top %.2f on %s: the high of %s the "
                            + "decline began from", p.expectedTop(), endBar.date(), p.topDate());
                }
            }
        } else if (lastPop != null && lastPop.end() < 0) {
            about = lastPop;
            WedgePop p = pop(bars, lastPop);
            double fromPivot = (close / p.pivot() - 1) * 100;
            double buyLimit = p.pivot() * (1 + criteria.buyRangePct() / 100);
            String popped = String.format(Locale.ROOT, "popped over the pivot %.2f on %s at %.1fx volume%s",
                    p.pivot(), p.popDate(), p.volumeRatio(), p.gap() ? ", on a gap up" : "");
            if (recent != null && close >= p.pivot() && close <= buyLimit) {
                signal = WedgePopSignal.BUY_RANGE;
                reason = String.format(Locale.ROOT, "%s; %.1f%% above it, buy range to %.2f; stop %.2f", popped,
                        fromPivot, buyLimit, p.stop());
            } else {
                signal = WedgePopSignal.IN_TREND;
                reason = popped + "; " + (close < p.pivot()
                        ? String.format(Locale.ROOT, "back %.1f%% under the pivot, above the stop %.2f", -fromPivot,
                        p.stop())
                        : String.format(Locale.ROOT, "%.1f%% above the pivot, past the %.0f%% buy range", fromPivot,
                        criteria.buyRangePct()))
                        + String.format(Locale.ROOT, "; expected top %.2f", p.expectedTop());
            }
        } else if (forming != null && close <= forming.pivot()
                && close >= forming.pivot() * (1 - criteria.nearPivotPct() / 100)) {
            signal = WedgePopSignal.NEAR_PIVOT;
            reason = String.format(Locale.ROOT, "%.1f%% under the pivot %.2f of a wedge off the low of %.2f on %s, "
                            + "on %.2fx the volume before the low; a close above it and both EMAs on %.1fx volume is "
                            + "the pop", (1 - close / forming.pivot()) * 100, forming.pivot(), forming.low(),
                    forming.lowDate(), now.dryUp(), criteria.popVolumeRatio());
        } else if (forming != null && close < forming.pivot() * (1 - criteria.nearPivotPct() / 100)) {
            signal = WedgePopSignal.PULLBACK;
            reason = String.format(Locale.ROOT, "pulled back %.1f%% under the pivot %.2f within a wedge off the low of "
                            + "%.2f on %s, on %.2fx the volume before the low; within %.0f%% of the pivot it is a "
                            + "setup again, and a close above it and both EMAs on %.1fx volume is the pop",
                    (1 - close / forming.pivot()) * 100, forming.pivot(), forming.low(), forming.lowDate(),
                    now.dryUp(), criteria.nearPivotPct(), criteria.popVolumeRatio());
        } else if (recent != null) {
            about = recent;
            signal = WedgePopSignal.POP_ENDED;
            WedgePop p = pop(bars, recent);
            reason = String.format(Locale.ROOT, "popped over the pivot %.2f on %s; ended on %s: %s", p.pivot(),
                    p.popDate(), p.endDate(), switch (p.end()) {
                        case FAILED -> "the pop failed";
                        case WEDGE_DROP -> "a wedge drop";
                        case TOP -> "reached the expected top";
                    });
        }
        return new WedgePopReading(latest.date(), close, fast[last], slow[last], pops,
                signal == WedgePopSignal.NEAR_PIVOT || signal == WedgePopSignal.PULLBACK ? forming : null, signal,
                recent != null,
                about == null ? null : pop(bars, about), reason);
    }

    /** The wedge whose last bar is {@code end}, or null when the bars up to it do not make one. */
    private Shape wedge(List<DailyBar> bars, double[] fast, double[] slow, int end) {
        int from = Math.max(0, end - criteria.lowWindow() + 1);
        int low = from;
        for (int i = from; i <= end; i++) {
            if (bars.get(i).low() < bars.get(low).low()) {
                low = i;
            }
        }
        if (end - low < criteria.minRetreat() || low - criteria.priorWindow() < 0) {
            return null;
        }
        int top = low - criteria.priorWindow();
        for (int i = top; i < low; i++) {
            if (bars.get(i).high() > bars.get(top).high()) {
                top = i;
            }
        }
        double bottom = bars.get(low).low();
        if (1 - bottom / bars.get(top).high() < criteria.minDeclinePct() / 100) {
            return null;
        }
        if (bars.get(low).close() >= slow[low]) {
            return null;
        }
        int pivotAt = low + 1;
        for (int i = low + 1; i <= end; i++) {
            if (bars.get(i).high() > bars.get(pivotAt).high()) {
                pivotAt = i;
            }
        }
        double pivot = bars.get(pivotAt).high();
        double spread = spread(fast, slow, end);
        double widest = 0;
        for (int i = Math.max(0, low - 10); i <= low; i++) {
            widest = Math.max(widest, spread(fast, slow, i));
        }
        if (spread > criteria.maxEmaSpreadPct() / 100 || spread > criteria.spreadShrink() * widest) {
            return null;
        }
        if (pivot > Math.max(fast[end], slow[end]) * (1 + criteria.pivotOverEmaPct() / 100)) {
            return null;
        }
        if ((pivot - bottom) / pivot > criteria.maxDepthPct() / 100) {
            return null;
        }
        if (low < VOLUME_AVERAGE) {
            return null;
        }
        double before = averageVolume(bars, low);
        double since = 0;
        for (int i = low + 1; i <= end; i++) {
            since += bars.get(i).volume();
        }
        since /= end - low;
        if (before <= 0 || since > criteria.dryUpVolumeRatio() * before) {
            return null;
        }
        return new Shape(low, pivotAt, top, since / before);
    }

    private static double spread(double[] fast, double[] slow, int i) {
        return Math.abs(fast[i] - slow[i]) / slow[i];
    }

    private static double averageVolume(List<DailyBar> bars, int day) {
        double sum = 0;
        for (int i = day - VOLUME_AVERAGE; i < day; i++) {
            sum += bars.get(i).volume();
        }
        return sum / VOLUME_AVERAGE;
    }

    private boolean pops(List<DailyBar> bars, double[] fast, double[] slow, int day, Shape shape) {
        DailyBar bar = bars.get(day);
        double pivot = bars.get(shape.pivotAt()).high();
        double average = averageVolume(bars, day);
        double range = bar.high() - bar.low();
        return bar.close() > pivot && bar.close() > fast[day] && bar.close() > slow[day]
                && average > 0 && bar.volume() >= criteria.popVolumeRatio() * average
                && range > 0 && (bar.close() - bar.low()) / range >= criteria.popClosePosition();
    }

    /** The bars after a pop, to its first sell signal. */
    private static Found follow(List<DailyBar> bars, double[] fast, double[] slow, int pop, Shape shape) {
        double stop = bars.get(pop).low();
        double top = bars.get(shape.top()).high();
        for (int i = pop + 1; i < bars.size(); i++) {
            DailyBar bar = bars.get(i);
            if (bar.close() < stop) {
                return new Found(shape, pop, i, WedgePop.End.FAILED);
            }
            if (bar.close() < fast[i] && bar.close() < slow[i]) {
                return new Found(shape, pop, i, WedgePop.End.WEDGE_DROP);
            }
            if (bar.high() >= top) {
                return new Found(shape, pop, i, WedgePop.End.TOP);
            }
        }
        return new Found(shape, pop, -1, null);
    }

    private static WedgePop pop(List<DailyBar> bars, Found f) {
        DailyBar day = bars.get(f.pop());
        LocalDate endDate = f.end() < 0 ? null : bars.get(f.end()).date();
        return new WedgePop(bars.get(f.shape().low()).date(), bars.get(f.shape().low()).low(),
                bars.get(f.shape().pivotAt()).date(), bars.get(f.shape().pivotAt()).high(),
                bars.get(f.shape().top()).date(), bars.get(f.shape().top()).high(), day.date(), day.close(),
                day.low(), day.volume() / averageVolume(bars, f.pop()), day.open() > bars.get(f.pop() - 1).high(),
                endDate, f.how());
    }
}
