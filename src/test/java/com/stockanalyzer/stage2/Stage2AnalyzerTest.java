package com.stockanalyzer.stage2;

import com.stockanalyzer.canslim.DailyBar;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntToDoubleFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** One stock's Stage 2 measures and where it stands against its EMAs. The bars are made up. */
class Stage2AnalyzerTest {

    static List<DailyBar> bars(int count, IntToDoubleFunction close) {
        List<DailyBar> bars = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            double c = close.applyAsDouble(i);
            bars.add(new DailyBar(LocalDate.of(2026, 1, 1).plusDays(i), c, c + 1, c - 0.5, c, 1_000_000));
        }
        return bars;
    }

    @Test
    @DisplayName("MDT is the close over its 126-session average, as Setups works it out; MDT30 the same 21 sessions back")
    void mdt() {
        // A rupee a session from 100: the 126 closes up to session i average 100 + i - 62.5.
        Stage2Analyzer.Measures m = Stage2Analyzer.measure(bars(200, i -> 100.0 + i));
        assertEquals(299 / 236.5, m.mdt(), 1e-12);
        assertEquals(278 / 215.5, m.mdt30(), 1e-12);
        assertEquals(LocalDate.of(2026, 1, 1).plusDays(199), m.asOf());
        assertEquals(299, m.close());
        assertEquals(298.5, m.low());

        assertNull(Stage2Analyzer.measure(bars(140, i -> 100.0)).mdt30(), "126 + 21 sessions are needed for MDT30");
        assertEquals(1.0, Stage2Analyzer.measure(bars(140, i -> 100.0)).mdt(), 1e-12);
    }

    @Test
    @DisplayName("across a split inside the six months, MDT is not read; a split before them does not count")
    void split() {
        Stage2Analyzer.Measures halved = Stage2Analyzer.measure(bars(200, i -> i < 150 ? 100.0 : 50.0));
        assertNull(halved.mdt());
        assertNull(halved.mdt30());
        Stage2Analyzer.Measures early = Stage2Analyzer.measure(bars(200, i -> i < 40 ? 100.0 : 50.0));
        assertEquals(1.0, early.mdt(), 1e-12, "sessions 74-199 hold no split");
        assertEquals(1.0, early.mdt30(), 1e-12, "nor do 53-178");
    }

    @Test
    @DisplayName("the EMAs start from the first close, as the Wedge Pop scan and the charts work them out")
    void emas() {
        List<DailyBar> bars = bars(60, i -> 100.0 + (i % 7));
        Stage2Analyzer.Measures m = Stage2Analyzer.measure(bars);
        double e = bars.getFirst().close();
        for (int i = 1; i < bars.size(); i++) {
            e = bars.get(i).close() * 2.0 / 11 + e * 9.0 / 11;
        }
        assertEquals(e, m.ema10(), 1e-9);
        assertNull(Stage2Analyzer.measure(bars(40, i -> 100.0)).ema50(), "fewer bars than its length");
    }

    @Test
    @DisplayName("stacked: close >= EMA 10 >= EMA 20 > EMA 50; equal 20 and 50 is not")
    void stacked() {
        assertTrue(measures(110, 109, 105, 104, 100).stacked());
        assertTrue(measures(105, 105, 105, 105, 100).stacked(), "the close on the 10, the 10 on the 20");
        assertFalse(measures(104, 103, 105, 106, 100).stacked(), "the close under the 10");
        assertFalse(measures(110, 109, 104, 105, 100).stacked(), "the 10 under the 20");
        assertFalse(measures(110, 109, 105, 100, 100).stacked(), "the 20 on the 50, not above it");
    }

    @Test
    @DisplayName("the deepest EMA the low reached within the touch margin is the pullback; else near the 10 or extended")
    void standing() {
        // EMAs 100 (10), 95 (20), 90 (50); the touch margin 1%, near 3%.
        assertEquals(new Stage2Analyzer.Standing(Stage2Signal.AT_EMA50, 50, 90), standing(102, 90.8));
        assertEquals(new Stage2Analyzer.Standing(Stage2Signal.AT_EMA50, 50, 90), standing(102, 85), "under it counts");
        assertEquals(new Stage2Analyzer.Standing(Stage2Signal.AT_EMA20, 20, 95), standing(102, 91));
        assertEquals(new Stage2Analyzer.Standing(Stage2Signal.AT_EMA20, 20, 95), standing(102, 95.9));
        assertEquals(new Stage2Analyzer.Standing(Stage2Signal.AT_EMA10, 10, 100), standing(102, 96));
        assertEquals(new Stage2Analyzer.Standing(Stage2Signal.AT_EMA10, 10, 100), standing(102, 100.9));
        assertEquals(new Stage2Analyzer.Standing(Stage2Signal.NEAR_EMA10, 10, 100), standing(102.9, 101.5),
                "the low 1.5% above: no touch, but the close is within 3%");
        assertEquals(new Stage2Analyzer.Standing(Stage2Signal.IN_STAGE2, 10, 100), standing(103.5, 101.5));
        assertTrue(Stage2Signal.AT_EMA20.pullback());
        assertFalse(Stage2Signal.NEAR_EMA10.pullback());
    }

    private static Stage2Analyzer.Standing standing(double close, double low) {
        return Stage2Analyzer.standing(new Stage2Analyzer.Measures(LocalDate.of(2026, 3, 2), close, low, 100.0, 95.0,
                90.0, 1.2, 1.1), 1, 3);
    }

    private static Stage2Analyzer.Measures measures(double close, double low, double ema10, double ema20, double ema50) {
        return new Stage2Analyzer.Measures(LocalDate.of(2026, 3, 2), close, low, ema10, ema20, ema50, 1.2, 1.1);
    }
}
