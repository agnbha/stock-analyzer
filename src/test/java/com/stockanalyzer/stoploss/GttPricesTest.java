package com.stockanalyzer.stoploss;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The trigger and limit price to set in a GTT for a stop. Made-up prices. */
class GttPricesTest {

    private final GttPrices prices = new GttPrices(0.5, 0.5);

    private String of(double stop) {
        GttPrices.Prices p = prices.forStop(stop);
        return p.trigger().toPlainString() + " / " + p.limit().toPlainString();
    }

    @Test
    @DisplayName("a multiple of 5 within 0.5% of the stop is the trigger, up or down; the limit is 0.5% under it, rounded down")
    void multipleOfFive() {
        assertEquals("810.00 / 805.95", of(812.35), "2.35 under, within 4.06");
        assertEquals("445.00 / 442.75", of(444.40), "0.60 over, within 2.22");
        assertEquals("1235.00 / 1228.80", of(1234.56), "over 1,000 the limit is on a 10-paise tick");
    }

    @Test
    @DisplayName("else the nearest whole rupee within 0.5%, else the stop itself")
    void wholeRupeeOrTheStop() {
        assertEquals("103.00 / 102.45", of(102.70), "105 is 2.30 away, over 0.51; 103 is 0.30");
        assertEquals("47.30 / 47.05", of(47.30), "45 and 47 are both further than 0.24");
        assertEquals("47.35 / 47.10", of(47.33), "the stop put on a 5-paise tick");
    }

    @Test
    @DisplayName("prices stay on a tick either of NSE's rules accepts")
    void ticks() {
        assertEquals(new BigDecimal("0.05"), GttPrices.tick(new BigDecimal("999.95")));
        assertEquals(new BigDecimal("0.10"), GttPrices.tick(new BigDecimal("1000")));
        assertEquals(new BigDecimal("0.50"), GttPrices.tick(new BigDecimal("5000")));
        assertEquals(BigDecimal.ONE, GttPrices.tick(new BigDecimal("10000")));
        assertEquals(BigDecimal.valueOf(5), GttPrices.tick(new BigDecimal("20000")));
        assertEquals("6545.00 / 6512.00", of(6543.20), "6512.275 down to a 50-paise tick");
        assertEquals("25010.00 / 24880.00", of(25012), "24884.95 down to a 5-rupee tick");
    }

    @Test
    @DisplayName("other margins come from the settings")
    void settings() {
        GttPrices.Prices p = new GttPrices(0.1, 1.0).forStop(812.35);
        assertEquals("812.00", p.trigger().toPlainString(), "810 is 2.35 away, over 0.81; 812 is 0.35");
        assertEquals("803.85", p.limit().toPlainString(), "1% under 812");
    }

    @Test
    void noStopNoPrices() {
        assertThrows(IllegalArgumentException.class, () -> prices.forStop(0));
    }
}
