package com.stockanalyzer.review;

/** What a fill was taken on, in a word; a buy's codes are ranked, the best setup first. */
public enum ReviewCode {
    // Buys
    BUY_RANGE(0),
    PULLBACK(1),
    NEAR_PIVOT(2),
    NEAR_EMA10(3),
    EXTENDED(4),
    NO_SETUP(5),
    // Sells
    AT_EMA10(0),
    AT_EMA20(0),
    AT_EMA50(0),
    AT_STOP(0),
    OWN_STOP(0),
    PROFIT_TAKEN(0),
    SOLD_OTHER(0),
    // Either
    INTRADAY(0);

    private final int rank;

    ReviewCode(int rank) {
        this.rank = rank;
    }

    /** A buy's setups in order of preference: a buy range before a pullback, before near a pivot, before extended. */
    public int rank() {
        return rank;
    }
}
