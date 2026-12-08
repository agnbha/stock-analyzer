package com.stockanalyzer.wedgepop;

import java.time.LocalDate;
import java.util.List;

/**
 * A stock's Wedge Pop reading as of its latest bar.
 *
 * @param pops      every pop found in the bars, oldest first
 * @param forming   the wedge the stock is in now, not yet popped, or null
 * @param signal    what the latest bar says
 * @param recentPop a pop in the last {@link WedgePopCriteria#recentPopSessions()} sessions, whatever came after it
 * @param pop       the pop the signal is about, or null for a wedge still forming
 * @param reason    the signal in words
 */
public record WedgePopReading(LocalDate asOf, double close, double ema10, double ema20, List<WedgePop> pops,
                              Wedge forming, WedgePopSignal signal, boolean recentPop, WedgePop pop, String reason) {

    /** A wedge not yet popped: its low, its pivot so far, and the high the decline began from. */
    public record Wedge(LocalDate lowDate, double low, LocalDate pivotDate, double pivot, LocalDate topDate,
                        double expectedTop) {
    }
}
