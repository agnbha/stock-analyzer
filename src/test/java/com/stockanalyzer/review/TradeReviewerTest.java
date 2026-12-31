package com.stockanalyzer.review;

import com.stockanalyzer.canslim.DailyBar;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Why a fill was taken, from made-up setups, EMAs, stops and costs. */
class TradeReviewerTest {

    private static final TradeReviewer REVIEWER = new TradeReviewer(new TradeReviewer.Settings(5, 5, 5, 1, 3));
    private static final TradeReviewer.Setup NONE = TradeReviewer.Setup.none();
    private static final TradeReviewer.Emas EMAS = new TradeReviewer.Emas(110.0, 105.0, 100.0);

    private static TradeReview buy(double price, TradeReviewer.Setup canSlim, TradeReviewer.Setup wedgePop,
                                   TradeReviewer.Emas stage2) {
        return REVIEWER.review(new TradeReviewer.Facts(1, "BUY", "CNC", price, canSlim, wedgePop, stage2, EMAS, null,
                null));
    }

    private static TradeReview sell(double price, TradeReviewer.Emas emas, TradeReviewer.Stop stop, Double cost) {
        return REVIEWER.review(new TradeReviewer.Facts(2, "SELL", "CNC", price, NONE, NONE, null, emas, stop, cost));
    }

    private static TradeReviewer.Setup pivot(double pivot) {
        return new TradeReviewer.Setup(true, "NONE", pivot);
    }

    @Test
    @DisplayName("a buy against a pivot: up to 5% over it the buy range, up to 5% under it near it, further over extended")
    void buysAgainstAPivot() {
        TradeReview inRange = buy(103, pivot(100), NONE, null);
        assertEquals(ReviewCode.BUY_RANGE, inRange.code());
        assertEquals("In CAN SLIM's buy range", inRange.reason());
        assertEquals(100.0, inRange.level());
        assertEquals(3.0, inRange.vsLevelPct());
        assertTrue(inRange.detail().startsWith("Bought 3.0% over CAN SLIM's pivot (100.00)."), inRange.detail());

        assertEquals(ReviewCode.BUY_RANGE, buy(100, pivot(100), NONE, null).code(), "at the pivot");
        assertEquals(ReviewCode.BUY_RANGE, buy(105, pivot(100), NONE, null).code(), "5% over, the edge");
        TradeReview near = buy(97, NONE, pivot(100), null);
        assertEquals(ReviewCode.NEAR_PIVOT, near.code());
        assertEquals("Near Wedge Pop's pivot", near.reason());
        assertEquals(-3.0, near.vsLevelPct());
        TradeReview extended = buy(112, pivot(100), NONE, null);
        assertEquals(ReviewCode.EXTENDED, extended.code());
        assertEquals("Extended past CAN SLIM's pivot", extended.reason());
        assertEquals(ReviewCode.NO_SETUP, buy(90, pivot(100), NONE, null).code(), "10% under a pivot is no setup");
    }

    @Test
    @DisplayName("Stage 2: within 1% over an EMA or under it a pullback to the longest one reached; within 3% over the "
            + "10-day near it; further over extended")
    void stage2() {
        TradeReview to20 = buy(105.5, NONE, NONE, EMAS);
        assertEquals(ReviewCode.PULLBACK, to20.code());
        assertEquals("Stage 2 pullback to EMA 20", to20.reason());
        assertEquals(105.0, to20.level());
        assertEquals("Stage 2 pullback to EMA 50", buy(99, NONE, NONE, EMAS).reason(), "under the 50 too");
        assertEquals("Stage 2 pullback to EMA 10", buy(110.9, NONE, NONE, EMAS).reason());
        assertEquals(ReviewCode.NEAR_EMA10, buy(113, NONE, NONE, EMAS).code(), "2.7% over the 10-day");
        assertEquals(ReviewCode.EXTENDED, buy(120, NONE, NONE, EMAS).code());
        assertEquals("Stage 2, extended", buy(120, NONE, NONE, EMAS).reason());
    }

    @Test
    @DisplayName("several setups: the best one is the reason - a buy range, then a pullback, near a pivot, extended - "
            + "and the rest are named after it")
    void theBestSetupWins() {
        TradeReview r = buy(113, pivot(110), new TradeReviewer.Setup(true, "NEAR_PIVOT", 116.0), EMAS);
        assertEquals(ReviewCode.BUY_RANGE, r.code(), "2.7% over CAN SLIM's pivot beats near Wedge Pop's");
        assertTrue(r.detail().contains("Also: Near Wedge Pop's pivot.") && r.detail().contains("Also: Stage 2, near EMA 10."),
                r.detail());
        TradeReview pullback = buy(106, pivot(90), new TradeReviewer.Setup(true, "PULLBACK", 100.0), null);
        assertEquals(ReviewCode.PULLBACK, pullback.code(), "Wedge Pop's pullback beats extended past CAN SLIM's pivot");
        assertEquals("Wedge Pop pullback", pullback.reason());
    }

    @Test
    @DisplayName("no setup: what each scan said, and where the price stood against the EMAs")
    void noSetup() {
        TradeReview r = buy(120, NONE, new TradeReviewer.Setup(true, null, null), null);
        assertEquals(ReviewCode.NO_SETUP, r.code());
        assertEquals("No scan had it in a setup: CAN SLIM: no scan before it; Wedge Pop: not in its scan; Stage 2: not "
                + "in it. The price was 9.1% over the 10-day EMA, 14.3% over the 20-day, 20.0% over the 50-day.", r.detail());
        assertNull(r.level());
        assertEquals("No scan had it in a setup: CAN SLIM: no pivot; Wedge Pop: no scan before it; Stage 2: not in it.",
                REVIEWER.review(new TradeReviewer.Facts(1, "BUY", "CNC", 50, new TradeReviewer.Setup(true, "NONE", null),
                        NONE, null, null, null, null)).detail(), "and with no bars before it, no EMAs");
    }

    @Test
    @DisplayName("a sell: at or under the longest EMA it came within 1% of; else at the suggested stop; else your own "
            + "stop under the cost, or profit taken over it")
    void sells() {
        TradeReview at20 = sell(105.5, EMAS, new TradeReviewer.Stop(98, "20-day EMA"), 110.0);
        assertEquals(ReviewCode.AT_EMA20, at20.code());
        assertEquals("At EMA 20", at20.reason());
        assertEquals("Sold 0.5% over the 20-day EMA (105.00) of the session before. The stop suggested was 98.00 "
                + "(20-day EMA). The shares cost 110.00: a 4.1% loss.", at20.detail());
        assertEquals(110.0, at20.cost());
        TradeReview under10 = sell(108, EMAS, null, null);
        assertEquals(ReviewCode.AT_EMA10, under10.code());
        assertEquals("Under EMA 10", under10.reason());
        assertEquals(ReviewCode.AT_EMA50, sell(90, EMAS, null, 120.0).code(), "well under the 50");

        TradeReviewer.Emas low = new TradeReviewer.Emas(80.0, 75.0, 70.0);
        TradeReview stop = sell(95.5, low, new TradeReviewer.Stop(95, "swing low"), 100.0);
        assertEquals(ReviewCode.AT_STOP, stop.code());
        assertEquals(95.0, stop.level());
        assertTrue(stop.detail().startsWith("Sold 0.5% over the stop suggested for the session (95.00, swing low)"),
                stop.detail());
        TradeReview own = sell(92, low, new TradeReviewer.Stop(85, "swing low"), 100.0);
        assertEquals(ReviewCode.OWN_STOP, own.code(), "8% under the cost, the suggested stop far under it");
        assertEquals(-8.0, own.vsLevelPct());
        TradeReview profit = sell(120, low, null, 100.0);
        assertEquals(ReviewCode.PROFIT_TAKEN, profit.code());
        assertTrue(profit.detail().contains("a 20.0% gain"), profit.detail());
        assertEquals(ReviewCode.SOLD_OTHER, sell(120, low, null, null).code(), "no cost on record");
    }

    @Test
    @DisplayName("an intraday fill is only marked so")
    void intraday() {
        TradeReview r = REVIEWER.review(new TradeReviewer.Facts(3, "BUY", "MIS", 103, pivot(100), NONE, EMAS, EMAS, null,
                null));
        assertEquals(ReviewCode.INTRADAY, r.code());
        assertEquals("Intraday (MIS)", r.reason());
    }

    @Test
    @DisplayName("the EMAs before a session: from the closes before it only, each blank while too few are held")
    void emasBefore() {
        List<DailyBar> bars = new ArrayList<>();
        LocalDate day = LocalDate.of(2026, 3, 2);
        for (int i = 0; i < 30; i++) {
            double close = i < 29 ? 100 : 500;
            bars.add(new DailyBar(day.plusDays(i), close, close, close, close, 1000));
        }
        TradeReviewer.Emas e = TradeReviewService.emasBefore(bars, day.plusDays(29));
        assertEquals(100.0, e.ema10(), 1e-9, "the 500 of the session itself is not read");
        assertEquals(100.0, e.ema20(), 1e-9);
        assertNull(e.ema50(), "29 closes are too few for a 50-day EMA");
        assertNull(TradeReviewService.emasBefore(bars, day), "nothing before the first bar");
        TradeReviewer.Emas after = TradeReviewService.emasBefore(bars, day.plusDays(30));
        assertEquals(100 + 400 * 2.0 / 11, after.ema10(), 1e-9);
    }
}
