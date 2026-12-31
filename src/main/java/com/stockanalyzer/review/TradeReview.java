package com.stockanalyzer.review;

/**
 * Why a fill was taken: its code, the reason in a few words and the facts behind it, the level it was read against (a
 * pivot, an EMA, the stop or the cost) and the price against that level in percent, and for a sell the average cost of
 * the shares it closed.
 */
public record TradeReview(long tradeId, ReviewCode code, String reason, String detail, Double level, Double vsLevelPct,
                          Double cost) {
}
