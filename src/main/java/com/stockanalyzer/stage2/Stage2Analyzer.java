package com.stockanalyzer.stage2;

import com.stockanalyzer.canslim.DailyBar;

import java.util.List;

/**
 * One stock's measures for Stage 2, from its daily bars, oldest first: MDT now and a month ago, the 10-, 20- and 50-day
 * EMAs, and where the last bar stands against them.
 *
 * <p>MDT is the close over the average close of the six months (126 sessions) up to it, as the Setups page works it out;
 * MDT30 the same 21 sessions back. The bars are not adjusted for splits and bonuses, so across a close under 0.65 or over
 * 1.5 times the one before inside those six months the ratio is not read. The EMAs start from the first close and run
 * over every bar, as the Wedge Pop scan and the charts work them out.
 */
public final class Stage2Analyzer {

    static final int MONTHS6 = 126;
    static final int MONTH = 21;
    static final double SPLIT_DOWN = 0.65;
    static final double SPLIT_UP = 1.5;

    private Stage2Analyzer() {
    }

    /** One stock's measures as of its last bar; an MDT is null without its six months, or across a split. */
    public record Measures(java.time.LocalDate asOf, double close, double low, Double ema10, Double ema20, Double ema50,
                           Double mdt, Double mdt30) {

        /** Close at or above the 10-day EMA, the 10 at or above the 20, the 20 above the 50. */
        public boolean stacked() {
            return ema10 != null && ema20 != null && ema50 != null
                    && close >= ema10 && ema10 >= ema20 && ema20 > ema50;
        }
    }

    /** Where a Stage 2 stock stands: its signal, and the EMA that is its pivot (its length and its value). */
    public record Standing(Stage2Signal signal, int pivotEma, double pivot) {
    }

    public static Measures measure(List<DailyBar> bars) {
        if (bars.isEmpty()) {
            return null;
        }
        int last = bars.size() - 1;
        DailyBar bar = bars.get(last);
        return new Measures(bar.date(), bar.close(), bar.low(), ema(bars, 10), ema(bars, 20), ema(bars, 50),
                mdt(bars, last), mdt(bars, last - MONTH));
    }

    /**
     * Where a stock that is in Stage 2 stands. The deepest EMA the day's low reached, within {@code touchPct} above it
     * (or under it), is a pullback to it; else a close within {@code nearPct} above the 10-day EMA is near it; else it
     * is extended. The pivot is the EMA touched, and the 10-day EMA otherwise: the next one a pullback comes to.
     */
    public static Standing standing(Measures m, double touchPct, double nearPct) {
        double touch = 1 + touchPct / 100.0;
        if (m.low() <= m.ema50() * touch) {
            return new Standing(Stage2Signal.AT_EMA50, 50, m.ema50());
        }
        if (m.low() <= m.ema20() * touch) {
            return new Standing(Stage2Signal.AT_EMA20, 20, m.ema20());
        }
        if (m.low() <= m.ema10() * touch) {
            return new Standing(Stage2Signal.AT_EMA10, 10, m.ema10());
        }
        if (m.close() <= m.ema10() * (1 + nearPct / 100.0)) {
            return new Standing(Stage2Signal.NEAR_EMA10, 10, m.ema10());
        }
        return new Standing(Stage2Signal.IN_STAGE2, 10, m.ema10());
    }

    /** The close of bar {@code at} over the average close of the 126 bars up to it; null without them or across a split. */
    static Double mdt(List<DailyBar> bars, int at) {
        int first = at - MONTHS6 + 1;
        if (first < 0) {
            return null;
        }
        double sum = 0;
        for (int i = first; i <= at; i++) {
            if (i > 0) {
                double ratio = bars.get(i).close() / bars.get(i - 1).close();
                if (ratio < SPLIT_DOWN || ratio > SPLIT_UP) {
                    return null;
                }
            }
            sum += bars.get(i).close();
        }
        return bars.get(at).close() / (sum / MONTHS6);
    }

    /** The EMA of the closes at the last bar, from the first close; null with fewer bars than its length. */
    static Double ema(List<DailyBar> bars, int length) {
        if (bars.size() < length) {
            return null;
        }
        double k = 2.0 / (length + 1);
        double value = bars.getFirst().close();
        for (int i = 1; i < bars.size(); i++) {
            value = bars.get(i).close() * k + value * (1 - k);
        }
        return value;
    }
}
