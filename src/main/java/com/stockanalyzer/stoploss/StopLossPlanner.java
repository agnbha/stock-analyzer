package com.stockanalyzer.stoploss;

import com.stockanalyzer.canslim.DailyBar;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Works out the stop to sell held shares at in the next session, from the stock's daily bars and what the shares cost,
 * and says what the stop rests on.
 *
 * <p>The supports under the close are the 10- and 20-day EMAs, a rising trend line through the swing lows, the low of
 * the key candle (the heaviest-volume up day of the last sessions, on well over the average volume), the swing low (the lowest low of the last
 * sessions), the last candle's low and the 50-day average. A stop sits a quarter of a normal day's swing (the average
 * true range, ATR) under its support, so a touch of the support does not set it off. A stop closer to the close than
 * a day's swing is noise, as a normal day would set it off, and one further than the loss cap (8%) risks too much; of
 * the rest the highest wins, as it gives back the least. With none left the stop is the loss cap under the close.
 *
 * <p>Shares in profit keep it where they can: the stop is raised to the average cost, so the gain is not turned into a
 * loss, and from a 5% gain to keep half the gain - unless that level is itself within a day's swing of the close,
 * where a normal day would set it off. Then the chart's stop stands, and the reason says it gives the gain back.
 *
 * <p>Pure: it is given the bars, oldest first, the last the session the stop is worked out after.
 */
public final class StopLossPlanner {

    static final int EMA_FAST = 10;
    static final int EMA_SLOW = 20;
    static final int SMA_TREND = 50;
    private static final int AVERAGE_VOLUME_SESSIONS = 50;
    /** A day's swing taken for the ATR where there are too few bars to measure one. */
    private static final double FALLBACK_SWING_PCT = 2;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH);

    /**
     * A support under the close, and the stop that would rest on it.
     *
     * @param unusable why it is not the stop's (too close to the close, or too far under it); null when it could be
     */
    public record Support(StopBasis basis, double level, double stop, String detail, String unusable) {
        public boolean usable() {
            return unusable == null;
        }
    }

    /**
     * The stop for the session after {@code asOf}.
     *
     * @param atr         the average true range, null with too few bars to measure it
     * @param supports    every support under the close, the highest stop first
     * @param averageCost what a share cost; 0 where not known
     */
    public record Plan(LocalDate asOf, double close, Double atr, double stop, StopBasis basis, String why,
                       List<Support> supports, double averageCost) {

        public double pctUnderClose() {
            return (close - stop) / close * 100;
        }

        /** What the shares would make or lose if the stop sold them, against their cost; null without a cost. */
        public Double stopVsCostPct() {
            return averageCost > 0 ? (stop - averageCost) / averageCost * 100 : null;
        }

        /** The gain (or loss) at the close, against the cost; null without a cost. */
        public Double gainPct() {
            return averageCost > 0 ? (close - averageCost) / averageCost * 100 : null;
        }
    }

    private record Level(StopBasis basis, double price, String detail) {
    }

    private final StopLossCriteria criteria;
    private final BigDecimal tick;

    public StopLossPlanner(StopLossCriteria criteria) {
        this.criteria = criteria;
        this.tick = BigDecimal.valueOf(criteria.tickSize());
    }

    /**
     * @param bars        the stock's daily bars, oldest first; the last is the latest complete session
     * @param averageCost what a held share cost, 0 if not known
     */
    public Plan plan(List<DailyBar> bars, double averageCost) {
        if (bars.isEmpty()) {
            throw new IllegalArgumentException("no daily bars");
        }
        DailyBar latest = bars.getLast();
        double close = latest.close();
        Double atr = averageTrueRange(bars);
        double swing = atr != null ? atr : close * FALLBACK_SWING_PCT / 100;
        double buffer = criteria.bufferAtr() * swing;
        double minGap = criteria.minGapAtr() * swing;
        double furthest = close * (1 - criteria.maxRiskPct() / 100);
        String atrText = atr != null ? String.format(Locale.ROOT, "ATR %.2f", atr)
                : String.format(Locale.ROOT, "%.0f%% of the close, too few bars for an ATR", FALLBACK_SWING_PCT);

        List<Support> supports = new ArrayList<>();
        for (Level level : levels(bars)) {
            if (!(level.price() < close) || supports.stream().anyMatch(s -> Math.abs(s.level() - level.price()) < 1e-9)) {
                continue;
            }
            double stop = down(level.price() - buffer);
            String unusable = null;
            if (stop > close - minGap) {
                unusable = String.format(Locale.ROOT, "within %s day's swing of the close", fraction(criteria.minGapAtr()));
            } else if (stop < furthest) {
                unusable = String.format(Locale.ROOT, "more than %s%% under the close", number(criteria.maxRiskPct()));
            }
            supports.add(new Support(level.basis(), level.price(), stop, level.detail(), unusable));
        }
        supports.sort(Comparator.comparingDouble(Support::stop).reversed());

        Support chosen = supports.stream().filter(Support::usable).findFirst().orElse(null);
        double stop;
        StopBasis basis;
        String why;
        if (chosen != null) {
            stop = chosen.stop();
            basis = chosen.basis();
            why = String.format(Locale.ROOT, "%s; the stop sits %s day's swing (%s) under it",
                    chosen.detail(), fraction(criteria.bufferAtr()), atrText);
        } else {
            stop = up(furthest);
            basis = StopBasis.MAX_RISK;
            Support nearest = supports.isEmpty() ? null : supports.getFirst();
            why = String.format(Locale.ROOT, "no support between %s day's swing (%s) and %s%% under the close%s; "
                            + "the stop caps the loss at %s%% under the close %.2f", fraction(criteria.minGapAtr()), atrText,
                    number(criteria.maxRiskPct()), nearest == null ? ""
                            : String.format(Locale.ROOT, " (the nearest, the %s at %.2f, is %s)",
                            nearest.basis().label(), nearest.level(), nearest.unusable()),
                    number(criteria.maxRiskPct()), close);
        }

        if (averageCost > 0 && close > averageCost) {
            double gainPct = (close - averageCost) / averageCost * 100;
            double breakeven = up(averageCost);
            double lock = up(averageCost + criteria.lockSharePct() / 100 * (close - averageCost));
            StopBasis floorBasis = null;
            double floor = 0;
            if (gainPct >= criteria.lockFromPct() && lock <= close - minGap) {
                floorBasis = StopBasis.PROFIT_LOCK;
                floor = lock;
            } else if (breakeven <= close - minGap) {
                floorBasis = StopBasis.BREAKEVEN;
                floor = breakeven;
            }
            String chart = String.format(Locale.ROOT, "the chart's own stop, the %s at %.2f", basis.label(), stop);
            if (floorBasis != null && floor > stop) {
                why = floorBasis == StopBasis.PROFIT_LOCK
                        ? String.format(Locale.ROOT, "keeps %s%% of the %.1f%% gain over your average cost %.2f (%s, "
                                        + "would give more of it back)", number(criteria.lockSharePct()), gainPct,
                                averageCost, chart)
                        : String.format(Locale.ROOT, "your average cost %.2f, so the %.1f%% gain is not turned into a "
                                + "loss (%s, is under it)", averageCost, gainPct, chart);
                stop = floor;
                basis = floorBasis;
            } else if (floorBasis == null && stop < averageCost) {
                why += String.format(Locale.ROOT, "; the %.1f%% gain is within %s day's swing of your cost %.2f, too "
                                + "close to keep without a normal day selling it, so this stop gives it back",
                        gainPct, fraction(criteria.minGapAtr()), averageCost);
            }
        }
        return new Plan(latest.date(), close, atr, stop, basis, why, List.copyOf(supports), averageCost);
    }

    private List<Level> levels(List<DailyBar> bars) {
        List<Level> levels = new ArrayList<>();
        int last = bars.size() - 1;
        if (bars.size() >= 2 * EMA_FAST) {
            double ema = ema(bars, EMA_FAST);
            levels.add(new Level(StopBasis.EMA_10, ema, String.format(Locale.ROOT,
                    "the 10-day EMA at %.2f, the short-term trend the stock rides over", ema)));
        }
        if (bars.size() >= 2 * EMA_SLOW) {
            double ema = ema(bars, EMA_SLOW);
            levels.add(new Level(StopBasis.EMA_20, ema, String.format(Locale.ROOT,
                    "the 20-day EMA at %.2f, the medium-term trend", ema)));
        }
        Level trend = trendLine(bars);
        if (trend != null) {
            levels.add(trend);
        }
        Level key = keyCandle(bars);
        if (key != null) {
            levels.add(key);
        }
        int swingFrom = Math.max(0, bars.size() - criteria.swingSessions());
        int lowest = swingFrom;
        for (int i = swingFrom; i <= last; i++) {
            if (bars.get(i).low() < bars.get(lowest).low()) {
                lowest = i;
            }
        }
        levels.add(new Level(StopBasis.SWING_LOW, bars.get(lowest).low(), String.format(Locale.ROOT,
                "the swing low %.2f of %s, the lowest of the last %d sessions", bars.get(lowest).low(),
                DAY.format(bars.get(lowest).date()), last - swingFrom + 1)));
        levels.add(new Level(StopBasis.LAST_LOW, bars.get(last).low(), String.format(Locale.ROOT,
                "the low of %s's candle, %.2f", DAY.format(bars.get(last).date()), bars.get(last).low())));
        if (bars.size() >= SMA_TREND) {
            double sum = 0;
            for (int i = bars.size() - SMA_TREND; i <= last; i++) {
                sum += bars.get(i).close();
            }
            double sma = sum / SMA_TREND;
            levels.add(new Level(StopBasis.SMA_50, sma, String.format(Locale.ROOT,
                    "the 50-day average at %.2f, the line a stock in an uptrend is defended at", sma)));
        }
        return levels;
    }

    /**
     * A rising line through two swing lows that no close since the first has fallen under, carried to the next
     * session. The latest swing low is tried first, with the nearest earlier, lower one; a line a later close broke
     * is no support.
     */
    private Level trendLine(List<DailyBar> bars) {
        int strength = criteria.pivotStrength();
        int last = bars.size() - 1;
        List<Integer> pivots = new ArrayList<>();
        for (int i = Math.max(strength, bars.size() - criteria.trendSessions()); i <= last - strength; i++) {
            if (swingLow(bars, i, strength)) {
                pivots.add(i);
            }
        }
        for (int b = pivots.size() - 1; b >= 1; b--) {
            int second = pivots.get(b);
            for (int a = b - 1; a >= 0; a--) {
                int first = pivots.get(a);
                double low1 = bars.get(first).low();
                double low2 = bars.get(second).low();
                if (low1 >= low2) {
                    continue;
                }
                double slope = (low2 - low1) / (second - first);
                boolean holds = true;
                for (int m = first; m <= last && holds; m++) {
                    holds = bars.get(m).close() >= low1 + slope * (m - first);
                }
                if (holds) {
                    double next = low1 + slope * (last + 1 - first);
                    return new Level(StopBasis.TREND_LINE, next, String.format(Locale.ROOT,
                            "a rising trend line through the lows of %s (%.2f) and %s (%.2f), at %.2f next session",
                            DAY.format(bars.get(first).date()), low1, DAY.format(bars.get(second).date()), low2, next));
                }
            }
        }
        return null;
    }

    private static boolean swingLow(List<DailyBar> bars, int i, int strength) {
        double low = bars.get(i).low();
        for (int j = i - strength; j <= i + strength; j++) {
            if (j == i) {
                continue;
            }
            double other = bars.get(j).low();
            if (j < i ? low >= other : low > other) {
                return false;
            }
        }
        return true;
    }

    /**
     * The low of the heaviest-volume up day (a close over the one before) of the last sessions, if it traded well over
     * the average of the 50 sessions before it: where buyers came in. None without 20 sessions to average.
     */
    private Level keyCandle(List<DailyBar> bars) {
        int last = bars.size() - 1;
        int key = -1;
        for (int i = Math.max(1, bars.size() - criteria.keyCandleSessions()); i <= last; i++) {
            DailyBar bar = bars.get(i);
            if (bar.close() > bars.get(i - 1).close() && bar.volume() > 0
                    && (key < 0 || bar.volume() >= bars.get(key).volume())) {
                key = i;
            }
        }
        if (key < 0) {
            return null;
        }
        DailyBar bar = bars.get(key);
        int from = Math.max(0, key - AVERAGE_VOLUME_SESSIONS);
        if (key - from < 20) {
            return null;
        }
        double sum = 0;
        for (int i = from; i < key; i++) {
            sum += bars.get(i).volume();
        }
        double ratio = sum > 0 ? bar.volume() / (sum / (key - from)) : 0;
        if (ratio < criteria.keyCandleVolumeRatio()) {
            return null;
        }
        return new Level(StopBasis.KEY_CANDLE_LOW, bar.low(), String.format(Locale.ROOT,
                "the low of %s's candle, %.2f: the heaviest-volume up day of the last %d sessions, on %.1fx the "
                        + "average volume", DAY.format(bar.date()), bar.low(),
                Math.min(criteria.keyCandleSessions(), last), ratio));
    }

    /** The mean true range of the last sessions; null with too few bars. */
    private Double averageTrueRange(List<DailyBar> bars) {
        int sessions = criteria.atrSessions();
        if (bars.size() < sessions + 1) {
            return null;
        }
        double sum = 0;
        for (int i = bars.size() - sessions; i < bars.size(); i++) {
            DailyBar bar = bars.get(i);
            double previous = bars.get(i - 1).close();
            sum += Math.max(bar.high() - bar.low(), Math.max(Math.abs(bar.high() - previous),
                    Math.abs(bar.low() - previous)));
        }
        return sum / sessions;
    }

    /** As the charts work it out: from the first bar's close, over every bar given. */
    static double ema(List<DailyBar> bars, int length) {
        double alpha = 2.0 / (length + 1);
        double ema = bars.getFirst().close();
        for (int i = 1; i < bars.size(); i++) {
            ema += alpha * (bars.get(i).close() - ema);
        }
        return ema;
    }

    private double down(double price) {
        return BigDecimal.valueOf(price).divide(tick, 0, RoundingMode.FLOOR).multiply(tick).doubleValue();
    }

    private double up(double price) {
        return BigDecimal.valueOf(price).divide(tick, 0, RoundingMode.CEILING).multiply(tick).doubleValue();
    }

    /** 0.25 as "a quarter of a", 0.5 as "half a", anything else as "0.3x a". */
    private static String fraction(double share) {
        if (share == 0.25) {
            return "a quarter of a";
        }
        if (share == 0.5) {
            return "half a";
        }
        if (share == 1) {
            return "a";
        }
        return number(share) + "x a";
    }

    private static String number(double value) {
        return value == Math.rint(value) ? String.valueOf((long) value) : String.valueOf(value);
    }
}
