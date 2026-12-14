package com.stockanalyzer.canslim;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The shape of a base: a flat base, a double bottom (a W, its pivot the middle peak), or any other base. The bars are
 * invented: each opens at the previous close, so a bar's high and low are its open and close.
 */
class BasePatternTest {

    private final PriceActionAnalyzer analyzer = new PriceActionAnalyzer(CanSlimCriteria.defaults());
    private final CanSlimEvaluator evaluator = new CanSlimEvaluator(CanSlimCriteria.defaults());

    /**
     * A run-up to 200 (bar 70), down to 150 (the first low, bar 85), back up to {@code middle} (bar 95), down to
     * {@code secondLow} (bar 107), and up to 178 over ten bars.
     */
    private static TestBars w(double middle, double secondLow) {
        return TestBars.from(100).trend(200, 70).trend(150, 15).trend(middle, 10).trend(secondLow, 12).trend(178, 10);
    }

    private static LocalDate day(int index) {
        return TestBars.START.plusDays(index);
    }

    @Test
    @DisplayName("a base no deeper than 15% is a flat base, its pivot its high")
    void flatBase() {
        PriceAction.Base base = analyzer.analyze(TestBars.from(100).trend(150, 70).range(138, 146, 38)
                .add(144, 1000).build()).base();

        assertEquals(PriceAction.Pattern.FLAT_BASE, base.pattern());
        assertEquals(150.0, base.pivot(), 1e-9);
        assertEquals(base.high(), base.pivot(), 1e-9);
        assertEquals(base.highDate(), base.pivotDate());
    }

    @Test
    @DisplayName("a W whose second low undercuts the first is a double bottom, its pivot the middle peak")
    void doubleBottom() {
        PriceAction.Base base = analyzer.analyze(w(185, 147).build()).base();

        assertEquals(PriceAction.Pattern.DOUBLE_BOTTOM, base.pattern());
        assertEquals(185.0, base.pivot(), 1e-9, "the middle peak");
        assertEquals(day(95), base.pivotDate());
        assertEquals(200.0, base.high(), 1e-9, "the base still starts at its high");
        assertEquals(day(70), base.highDate());
        assertEquals(47, base.sessions(), "measured from the base's high");
        assertEquals(26.5, base.depthPct(), 0.01, "and so is the depth");
        assertEquals(Bars.pctChange(185, 178), base.pctFromPivot(), 1e-9, "the close against the middle peak");
    }

    @Test
    @DisplayName("a close through the middle peak on volume is the double bottom's breakout")
    void breakoutThroughTheMiddlePeak() {
        PriceAction pa = analyzer.analyze(w(185, 147).add(187, 3000).build());

        assertNotNull(pa.breakout());
        assertEquals(185.0, pa.breakout().pivot(), 1e-9);
        assertEquals(PriceAction.Pattern.DOUBLE_BOTTOM, pa.breakout().pattern());
        assertEquals(0, pa.breakout().sessionsAgo());
    }

    @Test
    @DisplayName("the box of a double bottom keeps the base's high as its top, and carries the middle peak as its buy point")
    void boxOfADoubleBottom() {
        List<BaseMark> marks = analyzer.basesIn(w(185, 147).add(187, 3000).build());

        BaseMark breakout = marks.stream().filter(m -> m.kind() == BaseMark.Kind.BREAKOUT).findFirst().orElseThrow();
        assertEquals(day(70), breakout.pivotDate());
        assertEquals(200.0, breakout.pivot(), 1e-9);
        assertEquals(185.0, breakout.buyPoint(), 1e-9);
        assertEquals(PriceAction.Pattern.DOUBLE_BOTTOM, breakout.pattern());
        assertEquals(day(118), breakout.endDate());
    }

    @Test
    @DisplayName("not a double bottom: a second low too far under the first, a middle peak that won little back, or one just made")
    void notAW() {
        assertEquals(PriceAction.Pattern.BASE, analyzer.analyze(w(185, 140).build()).base().pattern(),
                "the first low 7% above the second: a falling base, not a W");
        assertEquals(PriceAction.Pattern.BASE, analyzer.analyze(w(165, 147).build()).base().pattern(),
                "the middle peak won back 30% of the fall, under 40%");

        PriceAction.Base fresh = analyzer.analyze(TestBars.from(100).trend(200, 70).trend(150, 15).trend(185, 10)
                .trend(147, 12).add(148, 1000).add(149, 1000).build()).base();
        assertEquals(PriceAction.Pattern.BASE, fresh.pattern(), "the second low two sessions old may not hold");
        assertEquals(200.0, fresh.pivot(), 1e-9, "the pivot is the base's high");
    }

    @Test
    @DisplayName("a W the stock ran more than the buy range past is spent: the base's high is the pivot again")
    void spentW() {
        PriceAction.Base base = analyzer.analyze(w(185, 147).trend(196, 4).trend(180, 6).build()).base();

        assertEquals(PriceAction.Pattern.BASE, base.pattern());
        assertEquals(200.0, base.pivot(), 1e-9);
    }

    @Test
    @DisplayName("the signal names the pattern, and a double bottom says where its pivot comes from")
    void reasonsNameThePattern() {
        ScreenedStock grower = new ScreenedStock("GROW", "Grower", Map.of(
                ScreenerRatios.QTR_PROFIT_GROWTH, 60.0, ScreenerRatios.QTR_SALES_GROWTH, 35.0,
                ScreenerRatios.PROFIT_GROWTH_3Y, 40.0, ScreenerRatios.ROE, 25.0));
        MarketAssessment uptrend = new MarketAssessment("IDX", LocalDate.of(2025, 6, 1),
                MarketState.CONFIRMED_UPTREND, 100.0, 95.0, null, 0, "test");

        CanSlimScore setup = evaluator.evaluate("GROW", CanSlimScore.Source.SCREENER, grower,
                analyzer.analyze(w(185, 147).build()), 90, uptrend, null);
        assertEquals(CanSlimSignal.WATCH_SETUP, setup.signal(), setup.reason());
        assertTrue(setup.reason().contains("double bottom"), setup.reason());
        assertTrue(setup.reason().contains("the pivot is the W's middle peak on " + day(95)), setup.reason());
        assertTrue(setup.reason().contains("under the pivot 185.00"), setup.reason());

        CanSlimScore breakout = evaluator.evaluate("GROW", CanSlimScore.Source.SCREENER, grower,
                analyzer.analyze(w(185, 147).add(187, 3000).build()), 90, uptrend, null);
        assertEquals(CanSlimSignal.BUY_BREAKOUT, breakout.signal(), breakout.reason());
        assertTrue(breakout.reason().startsWith("broke out of a double bottom over the pivot 185.00"),
                breakout.reason());

        CanSlimScore flat = evaluator.evaluate("GROW", CanSlimScore.Source.SCREENER, grower,
                analyzer.analyze(TestBars.from(100).trend(150, 70).range(138, 146, 38).add(144, 1000).build()),
                90, uptrend, null);
        assertTrue(flat.reason().contains("-session flat base "), flat.reason());
    }
}
