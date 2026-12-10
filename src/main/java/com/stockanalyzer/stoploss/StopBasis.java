package com.stockanalyzer.stoploss;

/** What a suggested stop rests on: a support under the price, the cost of the shares, or, failing both, a loss cap. */
public enum StopBasis {
    EMA_10("10-day EMA"),
    EMA_20("20-day EMA"),
    TREND_LINE("rising trend line"),
    KEY_CANDLE_LOW("key candle's low"),
    SWING_LOW("swing low"),
    LAST_LOW("last candle's low"),
    SMA_50("50-day average"),
    PROFIT_LOCK("part of the gain kept"),
    BREAKEVEN("average cost"),
    MAX_RISK("loss cap");

    private final String label;

    StopBasis(String label) {
        this.label = label;
    }

    /** A few words for a column or a notification's title. */
    public String label() {
        return label;
    }
}
