package com.stockanalyzer.store;

import com.stockanalyzer.canslim.BaseMark;
import com.stockanalyzer.canslim.CanSlimScore;
import com.stockanalyzer.canslim.MarketAssessment;

import java.util.List;
import java.util.Map;

/** Each CAN SLIM scan: the market reading it made and every stock it scored. */
public interface CanSlimRepository {

    /**
     * Records one scan in a single transaction and returns its id.
     *
     * @param scores keyed by instrument id
     */
    long saveRun(long runAtEpoch, String query, int screened, MarketAssessment market,
                 Map<Long, CanSlimScore> scores);

    /**
     * Drops the whole-market scores of all but the newest {@code keepRuns} scans that had any. A market
     * scan stores a row for every ranked listing - thousands a night - which the history of a
     * signal does not need; the scores of holdings and of screened companies are never pruned.
     */
    void pruneMarketScores(int keepRuns);

    /**
     * Replaces each listed stock's bases with the ones given, in a single transaction; a stock given none has none
     * left. Stocks not in the map are untouched.
     *
     * @param bases keyed by instrument id, each list oldest first
     */
    void saveBases(Map<Long, List<BaseMark>> bases);

    /**
     * Replaces every stock's RS rating with the ones a market scan ranked: the whole field, not only the stocks it scored.
     *
     * @param ratings keyed by instrument id
     */
    void replaceRatings(long runId, Map<Long, Rating> ratings);

    /** A stock's RS rating in a market scan, and the weighted return it ranks by. */
    record Rating(java.time.LocalDate asOf, int rsRating, double weightedReturn) {
    }

    /** The instrument ids the latest scan scored: the stocks the CAN SLIM chart can be asked for. */
    List<Long> latestScoredInstruments();
}
