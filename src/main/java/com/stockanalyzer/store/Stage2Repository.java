package com.stockanalyzer.store;

import com.stockanalyzer.stage2.Stage2Reading;

import java.time.LocalDate;
import java.util.Map;

/** Where the Stage 2 scan keeps what it reads: a row per session read, and that session's Stage 2 stocks. */
public interface Stage2Repository {

    /**
     * Stores the Stage 2 stocks as of one session in a transaction, replacing any run stored for the same session. Runs
     * beyond the newest {@code keepRuns} sessions are dropped.
     *
     * @param ranked  how many stocks had both MDTs to be ranked by
     * @param members the Stage 2 stocks, keyed by instrument id
     * @return the run's id
     */
    long save(long runAtEpoch, LocalDate asOf, int ranked, Map<Long, Stage2Reading> members, int keepRuns);

    /** The sessions a run is stored for. */
    java.util.Set<LocalDate> sessionsStored();
}
