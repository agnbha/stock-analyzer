package com.stockanalyzer.wedgepop;

import java.time.LocalDate;

/**
 * One Wedge Pop found in a stock's daily bars, and how it ended if it has.
 *
 * @param lowDate     the wedge's low: the bottom of the drop the stock snapped back from
 * @param pivotDate   the day of the pivot: the highest high between the low and the pop
 * @param topDate     the day of the high the decline began from
 * @param expectedTop that high: where the stock was before it fell, and the target of the move back up
 * @param popDate     the day it closed over the pivot and both EMAs, on increased volume
 * @param stop        the pop day's low: a close under it means the pop failed
 * @param volumeRatio the pop day's volume against its 50-day average
 * @param gap         the pop day opened above the day before's high
 * @param endDate     the day of the first sell signal after the pop, or null while it lasts
 * @param end         which sell signal, or null while it lasts
 */
public record WedgePop(LocalDate lowDate, double low, LocalDate pivotDate, double pivot, LocalDate topDate,
                       double expectedTop, LocalDate popDate, double popClose, double stop, double volumeRatio,
                       boolean gap, LocalDate endDate, End end) {

    public enum End {
        /** Closed under the pop day's low: back inside the wedge. */
        FAILED,
        /** Closed under both the 10- and 20-day EMAs: a Wedge Drop, the trend has broken. */
        WEDGE_DROP,
        /** Traded up to the expected top. */
        TOP
    }
}
