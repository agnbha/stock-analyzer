package com.stockanalyzer.stage2;

/**
 * Where a Stage 2 stock stands against its EMAs, the buy point first. A Stage 2 stock closes at or above its 10-day EMA,
 * so a pullback to the 20- or 50-day EMA is read from the day's low: the low came down to the EMA while the close held.
 */
public enum Stage2Signal {
    /** The day's low reached the 50-day EMA (within the touch margin above it, or under it). */
    AT_EMA50,
    /** The day's low reached the 20-day EMA. */
    AT_EMA20,
    /** The day's low reached the 10-day EMA. */
    AT_EMA10,
    /** No EMA touched, but the close is within the near margin above the 10-day EMA. */
    NEAR_EMA10,
    /** In Stage 2, further above the 10-day EMA: extended, nothing to buy. */
    IN_STAGE2;

    /** True for a pullback to one of the EMAs: the buy point. */
    public boolean pullback() {
        return this == AT_EMA50 || this == AT_EMA20 || this == AT_EMA10;
    }
}
