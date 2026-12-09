package com.stockanalyzer.wedgepop;

/** What a stock's latest bar says about its Wedge Pop, most urgent first. */
public enum WedgePopSignal {
    /** The pop failed: a close under the pop day's low, in the last few sessions. */
    SELL_FAILED,
    /** A Wedge Drop: a close under both EMAs after the pop, in the last few sessions. */
    SELL_WEDGE_DROP,
    /** The expected top was reached, in the last few sessions. */
    SELL_TOP,
    /** Popped recently and still within the buy range above the pivot. */
    BUY_RANGE,
    /** Popped and no sell signal since, but past the buy range or back under the pivot. */
    IN_TREND,
    /** In a wedge, its close just under the pivot. */
    NEAR_PIVOT,
    /** In a wedge, but its close has pulled back further under the pivot than a setup is. */
    PULLBACK,
    /** Popped recently, and a sell signal has already ended it. */
    POP_ENDED,
    /** Nothing to show. */
    NONE
}
