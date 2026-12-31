package com.stockanalyzer.store;

import com.stockanalyzer.review.TradeReview;
import com.stockanalyzer.review.TradeReviewer;

import java.time.LocalDate;
import java.util.List;

/** The fills to review with what the scans and the stops said before each, and the reviews worked out. */
public interface TradeReviewRepository {

    /** A fill, its stock and session, and what was known before it (the EMAs of its bars are left for the caller). */
    record Pending(long instrumentId, LocalDate session, TradeReviewer.Facts facts) {
    }

    /** Every fill on record, oldest first. */
    List<Pending> pending();

    /** Replaces every review with these. */
    void replaceAll(List<TradeReview> reviews, long computedAtEpoch);
}
