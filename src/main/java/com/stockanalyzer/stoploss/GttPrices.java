package com.stockanalyzer.stoploss;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * The trigger and limit price to set in a sell GTT for a stop.
 *
 * <p>The trigger is the stop moved to a round price close to it: the nearest multiple of ₹5 when that is within
 * {@code roundPct} of the stop, else the nearest whole rupee when that is, else the stop itself. The limit, the price the
 * sell order carries once the trigger fires, is {@code limitPct} under the trigger, rounded down. A gap down that opens
 * under the limit leaves the order unfilled: that is the price of a limit.
 *
 * <p>Both are put on a tick the exchange accepts. NSE's tick depends on the price (₹0.01 under ₹250, ₹0.05 to ₹1,000,
 * ₹0.10 to ₹5,000, ₹0.50 to ₹10,000, ₹1 to ₹20,000, ₹5 above), where it was ₹0.05 for every price before; the ticks here
 * are the coarser of the two at each price, so either rule accepts them.
 */
public final class GttPrices {

    private static final BigDecimal FIVE = BigDecimal.valueOf(5);
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    public record Prices(BigDecimal trigger, BigDecimal limit) {
    }

    private final BigDecimal roundPct;
    private final BigDecimal limitPct;

    public GttPrices(double roundPct, double limitPct) {
        this.roundPct = BigDecimal.valueOf(roundPct);
        this.limitPct = BigDecimal.valueOf(limitPct);
    }

    public Prices forStop(double stop) {
        if (!(stop > 0)) {
            throw new IllegalArgumentException("A stop must be above zero: " + stop);
        }
        BigDecimal exact = BigDecimal.valueOf(stop);
        BigDecimal margin = exact.multiply(roundPct).divide(HUNDRED, 10, RoundingMode.HALF_UP);
        BigDecimal trigger = exact;
        BigDecimal five = exact.divide(FIVE, 0, RoundingMode.HALF_UP).multiply(FIVE);
        BigDecimal whole = exact.setScale(0, RoundingMode.HALF_UP);
        if (five.signum() > 0 && five.subtract(exact).abs().compareTo(margin) <= 0) {
            trigger = five;
        } else if (whole.signum() > 0 && whole.subtract(exact).abs().compareTo(margin) <= 0) {
            trigger = whole;
        }
        trigger = onTick(trigger, RoundingMode.HALF_UP);
        BigDecimal limit = trigger.multiply(BigDecimal.ONE.subtract(limitPct.divide(HUNDRED, 10, RoundingMode.HALF_UP)));
        limit = onTick(limit, RoundingMode.FLOOR);
        return new Prices(trigger.setScale(2, RoundingMode.UNNECESSARY), limit.setScale(2, RoundingMode.UNNECESSARY));
    }

    /** The smallest step a price may move by at this price, under either of NSE's rules. */
    static BigDecimal tick(BigDecimal price) {
        if (price.compareTo(BigDecimal.valueOf(1_000)) < 0) {
            return new BigDecimal("0.05");
        }
        if (price.compareTo(BigDecimal.valueOf(5_000)) < 0) {
            return new BigDecimal("0.10");
        }
        if (price.compareTo(BigDecimal.valueOf(10_000)) < 0) {
            return new BigDecimal("0.50");
        }
        if (price.compareTo(BigDecimal.valueOf(20_000)) < 0) {
            return BigDecimal.ONE;
        }
        return FIVE;
    }

    private static BigDecimal onTick(BigDecimal price, RoundingMode mode) {
        BigDecimal tick = tick(price);
        BigDecimal stepped = price.divide(tick, 0, mode).multiply(tick);
        return stepped.signum() > 0 ? stepped : tick;
    }
}
