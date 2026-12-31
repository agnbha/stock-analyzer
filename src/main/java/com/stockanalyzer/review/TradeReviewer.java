package com.stockanalyzer.review;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Why a fill was taken, read from what the scans and the stops said before it. A buy is read against the setups of the
 * scans' last runs before the fill (CAN SLIM's and Wedge Pop's pivots, Stage 2's EMAs) and the price paid: in a buy
 * range, a pullback, near a pivot, extended past it, or no setup. A sell is read against the 10-, 20- and 50-day EMAs of
 * the session before it and the stop suggested for its session: near or under an EMA, at the suggested stop, or
 * neither: a stop of your own under the cost, or profit taken over it. Intraday (MIS) fills are only marked so.
 */
public final class TradeReviewer {

    /** The thresholds, in percent. */
    public record Settings(double canSlimBuyRangePct, double wedgePopBuyRangePct, double nearPivotPct, double touchPct,
                           double nearEmaPct) {
    }

    /** A scan's reading of the stock in its last run before the fill: whether one ran, its signal and its pivot. */
    public record Setup(boolean ran, String signal, Double pivot) {
        public static Setup none() {
            return new Setup(false, null, null);
        }
    }

    /** The 10-, 20- and 50-day EMAs, any of them blank when the bars are too few. */
    public record Emas(Double ema10, Double ema20, Double ema50) {
    }

    /** The stop suggested for the fill's session, and what it was set from. */
    public record Stop(double stop, String basis) {
    }

    /**
     * What was known before the fill. {@code stage2} holds the EMAs Stage 2 read the session before when the stock was
     * in Stage 2 then, else null; {@code emas} the EMAs of the bars before the fill's session; {@code cost} the average
     * cost of the shares a sell closed.
     */
    public record Facts(long tradeId, String side, String product, double price, Setup canSlim, Setup wedgePop,
                        Emas stage2, Emas emas, Stop stop, Double cost) {
    }

    private record Candidate(ReviewCode code, String reason, String detail, Double level) {
    }

    private final Settings settings;

    public TradeReviewer(Settings settings) {
        this.settings = settings;
    }

    public TradeReview review(Facts f) {
        if ("MIS".equalsIgnoreCase(f.product())) {
            return new TradeReview(f.tradeId(), ReviewCode.INTRADAY, "Intraday (MIS)",
                    "An intraday trade, squared off the same session.", null, null, f.cost());
        }
        return "SELL".equalsIgnoreCase(f.side()) ? sell(f) : buy(f);
    }

    // ---- buys ---------------------------------------------------------------------------------------------------------

    private TradeReview buy(Facts f) {
        double p = f.price();
        List<Candidate> found = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        pivotSetup("CAN SLIM", f.canSlim(), settings.canSlimBuyRangePct(), p, found, notes);
        pivotSetup("Wedge Pop", f.wedgePop(), settings.wedgePopBuyRangePct(), p, found, notes);
        if (f.wedgePop().ran() && "PULLBACK".equals(f.wedgePop().signal())) {
            found.add(new Candidate(ReviewCode.PULLBACK, "Wedge Pop pullback",
                    "Wedge Pop read a pullback in the wedge the evening before.", f.wedgePop().pivot()));
        }
        Emas s2 = f.stage2();
        if (s2 != null && s2.ema10() != null && s2.ema20() != null && s2.ema50() != null) {
            int touched = touched(p, s2);
            if (touched > 0) {
                double ema = ema(s2, touched);
                found.add(new Candidate(ReviewCode.PULLBACK, "Stage 2 pullback to EMA " + touched,
                        String.format(Locale.ROOT, "In Stage 2, bought %s the %d-day EMA (%.2f).", vs(p, ema), touched,
                                ema), ema));
            } else if (p <= s2.ema10() * (1 + settings.nearEmaPct() / 100)) {
                found.add(new Candidate(ReviewCode.NEAR_EMA10, "Stage 2, near EMA 10",
                        String.format(Locale.ROOT, "In Stage 2, bought %s the 10-day EMA (%.2f).", vs(p, s2.ema10()),
                                s2.ema10()), s2.ema10()));
            } else {
                found.add(new Candidate(ReviewCode.EXTENDED, "Stage 2, extended",
                        String.format(Locale.ROOT, "In Stage 2, but bought %s the 10-day EMA (%.2f).",
                                vs(p, s2.ema10()), s2.ema10()), s2.ema10()));
            }
        } else {
            notes.add("Stage 2: not in it");
        }
        if (found.isEmpty()) {
            String detail = "No scan had it in a setup: " + String.join("; ", notes) + "." + emaWords(p, f.emas());
            return new TradeReview(f.tradeId(), ReviewCode.NO_SETUP, "No setup", detail, null, null, null);
        }
        found.sort(Comparator.comparingInt(c -> c.code().rank()));
        Candidate best = found.getFirst();
        StringBuilder detail = new StringBuilder(best.detail());
        for (Candidate other : found.subList(1, found.size())) {
            detail.append(" Also: ").append(other.reason()).append('.');
        }
        return new TradeReview(f.tradeId(), best.code(), best.reason(), detail.toString(), best.level(),
                best.level() == null ? null : pct(p, best.level()), null);
    }

    private void pivotSetup(String scan, Setup setup, double buyRangePct, double p, List<Candidate> found,
                            List<String> notes) {
        if (!setup.ran()) {
            notes.add(scan + ": no scan before it");
            return;
        }
        if (setup.signal() == null) {
            notes.add(scan + ": not in its scan");
            return;
        }
        if (setup.pivot() == null || setup.pivot() <= 0) {
            notes.add(scan + ": no pivot");
            return;
        }
        double pivot = setup.pivot();
        double pct = pct(p, pivot);
        String where = String.format(Locale.ROOT, "Bought %s %s's pivot (%.2f).", vs(p, pivot), scan, pivot);
        if (pct >= 0 && pct <= buyRangePct) {
            found.add(new Candidate(ReviewCode.BUY_RANGE, "In " + scan + "'s buy range", where, pivot));
        } else if (pct < 0 && pct >= -settings.nearPivotPct()) {
            found.add(new Candidate(ReviewCode.NEAR_PIVOT, "Near " + scan + "'s pivot", where, pivot));
        } else if (pct > buyRangePct) {
            found.add(new Candidate(ReviewCode.EXTENDED, "Extended past " + scan + "'s pivot", where, pivot));
        } else {
            notes.add(String.format(Locale.ROOT, "%s: %.1f%% under its pivot", scan, -pct));
        }
    }

    // ---- sells --------------------------------------------------------------------------------------------------------

    private TradeReview sell(Facts f) {
        double p = f.price();
        Emas e = f.emas();
        String costWords = f.cost() == null ? "" : String.format(Locale.ROOT, " The shares cost %.2f: %s.", f.cost(),
                gain(p, f.cost()));
        int touched = e == null ? 0 : touched(p, e);
        if (touched > 0) {
            double ema = ema(e, touched);
            ReviewCode code = switch (touched) {
                case 10 -> ReviewCode.AT_EMA10;
                case 20 -> ReviewCode.AT_EMA20;
                default -> ReviewCode.AT_EMA50;
            };
            String stopWords = f.stop() == null ? "" : String.format(Locale.ROOT,
                    " The stop suggested was %.2f (%s).", f.stop().stop(), f.stop().basis());
            return new TradeReview(f.tradeId(), code, (p < ema ? "Under" : "At") + " EMA " + touched,
                    String.format(Locale.ROOT, "Sold %s the %d-day EMA (%.2f) of the session before.", vs(p, ema),
                            touched, ema) + stopWords + costWords, ema, pct(p, ema), f.cost());
        }
        if (f.stop() != null && p <= f.stop().stop() * (1 + settings.touchPct() / 100)) {
            return new TradeReview(f.tradeId(), ReviewCode.AT_STOP, "At the suggested stop",
                    String.format(Locale.ROOT, "Sold %s the stop suggested for the session (%.2f, %s); no EMA near.",
                            vs(p, f.stop().stop()), f.stop().stop(), f.stop().basis()) + costWords,
                    f.stop().stop(), pct(p, f.stop().stop()), f.cost());
        }
        String emaWords = emaWords(p, e);
        if (f.cost() == null) {
            return new TradeReview(f.tradeId(), ReviewCode.SOLD_OTHER, "No EMA or stop near",
                    "Sold away from the EMAs and the suggested stop; the cost of the shares is not on record." + emaWords,
                    null, null, null);
        }
        if (p < f.cost()) {
            return new TradeReview(f.tradeId(), ReviewCode.OWN_STOP, "Own stop, under cost",
                    String.format(Locale.ROOT, "Sold under the cost (%.2f: %s), away from the EMAs and the suggested "
                            + "stop: a stop of your own.", f.cost(), gain(p, f.cost())) + emaWords,
                    f.cost(), pct(p, f.cost()), f.cost());
        }
        return new TradeReview(f.tradeId(), ReviewCode.PROFIT_TAKEN, "Profit taken",
                String.format(Locale.ROOT, "Sold over the cost (%.2f: %s), away from the EMAs and the suggested stop.",
                        f.cost(), gain(p, f.cost())) + emaWords, f.cost(), pct(p, f.cost()), f.cost());
    }

    // ---- helpers ------------------------------------------------------------------------------------------------------

    /** The longest EMA the price came within the touch of or went under (50, then 20, then 10), else 0. */
    private int touched(double p, Emas e) {
        double t = 1 + settings.touchPct() / 100;
        if (e.ema50() != null && p <= e.ema50() * t) {
            return 50;
        }
        if (e.ema20() != null && p <= e.ema20() * t) {
            return 20;
        }
        if (e.ema10() != null && p <= e.ema10() * t) {
            return 10;
        }
        return 0;
    }

    private static double ema(Emas e, int length) {
        return switch (length) {
            case 10 -> e.ema10();
            case 20 -> e.ema20();
            default -> e.ema50();
        };
    }

    private static double pct(double p, double level) {
        return Math.round((p / level - 1) * 1000) / 10.0;
    }

    /** "2.1% over", "0.4% under" or "at". */
    private static String vs(double p, double level) {
        double pct = pct(p, level);
        if (pct == 0) {
            return "at";
        }
        return String.format(Locale.ROOT, "%.1f%% %s", Math.abs(pct), pct > 0 ? "over" : "under");
    }

    private static String gain(double p, double cost) {
        double pct = pct(p, cost);
        return pct >= 0 ? String.format(Locale.ROOT, "a %.1f%% gain", pct)
                : String.format(Locale.ROOT, "a %.1f%% loss", -pct);
    }

    private static String emaWords(double p, Emas e) {
        if (e == null || e.ema10() == null) {
            return "";
        }
        StringBuilder s = new StringBuilder(" The price was ").append(vs(p, e.ema10())).append(" the 10-day EMA");
        if (e.ema20() != null) {
            s.append(", ").append(vs(p, e.ema20())).append(" the 20-day");
        }
        if (e.ema50() != null) {
            s.append(", ").append(vs(p, e.ema50())).append(" the 50-day");
        }
        return s.append('.').toString();
    }
}
