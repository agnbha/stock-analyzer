package com.stockanalyzer.store;

import com.stockanalyzer.wedgepop.WedgePop;
import com.stockanalyzer.wedgepop.WedgePopReading;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Where the Wedge Pop scan keeps what it reads: a row per run, the signals of each, and every pop found. */
public interface WedgePopRepository {

    /** A stock with daily bars to read. */
    record Listing(long instrumentId, String symbol) {
    }

    /** The instruments of the segment that have daily bars. */
    List<Listing> listings(String segment);

    /**
     * Stores one run in a transaction: its signals (the stocks with something to show), and every pop found, which
     * replace the pops stored before. Signals older than the newest {@code keepRuns} runs are dropped.
     *
     * @return the run's id
     */
    long save(long runAtEpoch, LocalDate asOf, int scanned, Map<Long, WedgePopReading> signals,
              Map<Long, List<WedgePop>> pops, int keepRuns);

    /**
     * Replaces every stock's moving averages with the ones a run read, in a transaction.
     *
     * @param averages keyed by instrument id
     */
    void replaceAverages(Map<Long, Averages> averages);

    /** A stock's close and its EMAs of the close as of its latest bar; an EMA is null with fewer bars than its length. */
    record Averages(LocalDate asOf, double close, Double ema10, Double ema20, Double ema50, Double ema200) {
    }
}
