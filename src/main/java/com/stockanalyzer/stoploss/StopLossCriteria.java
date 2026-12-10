package com.stockanalyzer.stoploss;

/**
 * The settings of the stop-loss suggestions ({@code stoploss.*}).
 *
 * @param swingSessions     the swing low is the lowest low of this many sessions
 * @param keyCandleSessions the key candle is the heaviest-volume up day among this many sessions
 * @param keyCandleVolumeRatio and it trades at least this many times the average volume of the 50 sessions before it
 * @param trendSessions     a trend line is drawn through the swing lows of this many sessions
 * @param pivotStrength     a swing low on a trend line is lower than this many sessions on each side of it
 * @param atrSessions       the average true range (a normal day's swing) is taken over this many sessions
 * @param bufferAtr         a stop sits this many ATRs under the support it rests on, so a touch of the support does
 *                          not set it off
 * @param minGapAtr         a stop closer to the close than this many ATRs is noise: a normal day would set it off
 * @param maxRiskPct        a stop further than this under the close risks too much; with no support nearer, the stop
 *                          is this far under the close
 * @param lockFromPct       from this gain over the average cost, a stop keeps part of the gain, not only the cost
 * @param lockSharePct      the share of the gain such a stop keeps
 * @param tickSize          the smallest price step, in rupees; stops are rounded to it
 */
public record StopLossCriteria(int swingSessions, int keyCandleSessions, double keyCandleVolumeRatio,
                               int trendSessions, int pivotStrength,
                               int atrSessions, double bufferAtr, double minGapAtr, double maxRiskPct,
                               double lockFromPct, double lockSharePct, double tickSize) {

    public static StopLossCriteria defaults() {
        return new StopLossCriteria(10, 10, 1.5, 60, 2, 14, 0.25, 1, 8, 5, 50, 0.05);
    }
}
