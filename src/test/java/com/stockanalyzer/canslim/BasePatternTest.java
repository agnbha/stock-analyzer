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
 * The shape of a base: a flat base, a double bottom (a W, its pivot the middle peak), a cup with handle (its pivot the
 * handle's high), or any other base. The bars are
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

    /**
     * A run-up to 200 (bar 70), down to {@code low} (bar 90), back up to {@code right} (bar 110), then a handle down to
     * {@code handleLow} over {@code handleBars} bars and a step up to {@code last}.
     */
    private static TestBars cup(double low, double right, double handleLow, int handleBars, double last) {
        return TestBars.from(100).trend(200, 70).trend(low, 20).trend(right, 20).trend(handleLow, handleBars)
                .add(last, 1000);
    }

    /** A 25%-deep cup back to 190, then a handle down to 178 over six bars and up to 182: a cup with handle. */
    private static TestBars cupWithHandle() {
        return cup(150, 190, 178, 6, 182);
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
    @DisplayName("a W the stock ran more than the buy range past is spent: the base's high is the pivot again, or a handle's high once it has one")
    void spentW() {
        PriceAction.Base base = analyzer.analyze(w(185, 147).trend(196, 4).trend(188, 3).build()).base();

        assertEquals(PriceAction.Pattern.BASE, base.pattern());
        assertEquals(200.0, base.pivot(), 1e-9);

        PriceAction.Base withHandle = analyzer.analyze(w(185, 147).trend(196, 4).trend(180, 6).build()).base();
        assertEquals(PriceAction.Pattern.CUP_WITH_HANDLE, withHandle.pattern(),
                "a week's pullback after the run back to 196 is a handle: its high is the pivot");
        assertEquals(196.0, withHandle.pivot(), 1e-9);
    }

    @Test
    @DisplayName("a cup whose right side came back near its high, then pulled back a little, has its pivot at the handle's high")
    void handleHighIsThePivot() {
        PriceAction.Base base = analyzer.analyze(cupWithHandle().build()).base();

        assertEquals(PriceAction.Pattern.CUP_WITH_HANDLE, base.pattern());
        assertEquals(190.0, base.pivot(), 1e-9, "the handle's high");
        assertEquals(day(110), base.pivotDate());
        assertEquals(200.0, base.high(), 1e-9, "the base still starts at the cup's high");
        assertEquals(day(70), base.highDate());
        assertEquals(47, base.sessions(), "measured from the cup's high");
        assertEquals(25.0, base.depthPct(), 0.01, "the cup's depth");
        assertEquals(Bars.pctChange(190, 182), base.pctFromPivot(), 1e-9, "the close against the handle's high");
    }

    @Test
    @DisplayName("a close through the handle's high on volume is the breakout, and the box carries the handle's high")
    void breakoutThroughTheHandle() {
        PriceAction pa = analyzer.analyze(cupWithHandle().add(193, 3000).build());

        assertNotNull(pa.breakout());
        assertEquals(190.0, pa.breakout().pivot(), 1e-9);
        assertEquals(PriceAction.Pattern.CUP_WITH_HANDLE, pa.breakout().pattern());
        assertEquals(0, pa.breakout().sessionsAgo());

        BaseMark box = analyzer.basesIn(cupWithHandle().add(193, 3000).build()).stream()
                .filter(m -> m.kind() == BaseMark.Kind.BREAKOUT).findFirst().orElseThrow();
        assertEquals(day(70), box.pivotDate());
        assertEquals(200.0, box.pivot(), 1e-9, "the box's top is the cup's high");
        assertEquals(190.0, box.buyPoint(), 1e-9);
        assertEquals(PriceAction.Pattern.CUP_WITH_HANDLE, box.pattern());
    }

    @Test
    @DisplayName("no handle: a right side too far under the high, a handle too deep, too low in the cup, too short or too long, or a cup too short")
    void noHandle() {
        assertNoHandle(cup(150, 178, 172, 6, 174), "the right side came back to 11% under the high, more than 10%");
        assertNoHandle(cup(135, 195, 170, 6, 172), "the handle pulled back 12.8%, more than 12%");
        assertNoHandle(cup(140, 182, 167, 6, 169), "the handle fell under the cup's midpoint, 170");
        assertNoHandle(cup(150, 190, 182, 3, 184), "a handle of four sessions, under five");
        assertNoHandle(TestBars.from(100).trend(200, 70).trend(150, 20).trend(190, 20).range(180, 188, 30)
                .add(184, 1000), "a pullback of 30 sessions is part of the base, not a handle");
        assertNoHandle(TestBars.from(100).trend(200, 70).trend(160, 10).trend(192, 12).trend(184, 6)
                .add(186, 1000), "a cup of 29 sessions, under seven weeks");
    }

    @Test
    @DisplayName("a handle must trade on volume drying up: at most the 50-day average up to its high")
    void handleVolume() {
        assertNoHandle(handleOn(1500), "the handle traded 1.5 times the average volume");

        PriceAction.Base light = analyzer.analyze(handleOn(600).build()).base();
        assertEquals(PriceAction.Pattern.CUP_WITH_HANDLE, light.pattern(), "0.6 times the average: drying up");
        assertEquals(190.0, light.pivot(), 1e-9);
    }

    /** The cup of {@link #cupWithHandle()}, its six handle sessions on {@code volume} a session (1000 before them). */
    private static TestBars handleOn(long volume) {
        TestBars bars = TestBars.from(100).trend(200, 70).trend(150, 20).trend(190, 20);
        for (int i = 1; i <= 6; i++) {
            bars.add(190 - 2.0 * i, volume);
        }
        return bars.add(182, 1000);
    }

    private void assertNoHandle(TestBars bars, String why) {
        PriceAction.Base base = analyzer.analyze(bars.build()).base();
        assertEquals(PriceAction.Pattern.BASE, base.pattern(), why);
        assertEquals(200.0, base.pivot(), 1e-9, "the pivot is the cup's high: " + why);
    }

    @Test
    @DisplayName("the signal names the pattern, and a double bottom or a cup with handle says where its pivot comes from")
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

        CanSlimScore handle = evaluator.evaluate("GROW", CanSlimScore.Source.SCREENER, grower,
                analyzer.analyze(cupWithHandle().build()), 90, uptrend, null);
        assertEquals(CanSlimSignal.WATCH_SETUP, handle.signal(), handle.reason());
        assertTrue(handle.reason().contains("cup with handle"), handle.reason());
        assertTrue(handle.reason().contains("the pivot is the handle's high on " + day(110) + "; the cup's high is 200.00"),
                handle.reason());
    }
}
