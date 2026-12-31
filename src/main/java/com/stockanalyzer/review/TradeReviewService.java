package com.stockanalyzer.review;

import com.stockanalyzer.canslim.DailyBar;
import com.stockanalyzer.store.DailyBarRepository;
import com.stockanalyzer.store.TradeReviewRepository;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Works out why every fill on record was taken ({@link TradeReviewer}) and stores it for Account Overview. Every fill is
 * read again each time, so a fill reviewed before the evening's stops or lots were in is put right the next time.
 */
public final class TradeReviewService {

    /** How many fills were reviewed, by code. */
    public record Summary(int reviewed, Map<ReviewCode, Integer> byCode) {
    }

    private final TradeReviewRepository reviews;
    private final DailyBarRepository dailyBars;
    private final TradeReviewer reviewer;
    private final Clock clock;

    public TradeReviewService(TradeReviewRepository reviews, DailyBarRepository dailyBars, TradeReviewer reviewer,
                              Clock clock) {
        this.reviews = reviews;
        this.dailyBars = dailyBars;
        this.reviewer = reviewer;
        this.clock = clock;
    }

    public Summary review() {
        Map<Long, List<DailyBar>> bars = new HashMap<>();
        List<TradeReview> out = new ArrayList<>();
        Map<ReviewCode, Integer> byCode = new EnumMap<>(ReviewCode.class);
        for (TradeReviewRepository.Pending pending : reviews.pending()) {
            TradeReviewer.Facts f = pending.facts();
            TradeReviewer.Emas emas = "MIS".equalsIgnoreCase(f.product()) ? null
                    : emasBefore(bars.computeIfAbsent(pending.instrumentId(), dailyBars::find), pending.session());
            TradeReview review = reviewer.review(new TradeReviewer.Facts(f.tradeId(), f.side(), f.product(), f.price(),
                    f.canSlim(), f.wedgePop(), f.stage2(), emas, f.stop(), f.cost()));
            out.add(review);
            byCode.merge(review.code(), 1, Integer::sum);
        }
        reviews.replaceAll(out, clock.instant().getEpochSecond());
        return new Summary(out.size(), byCode);
    }

    /**
     * The 10-, 20- and 50-day EMAs of the closes before {@code day} (each from the first close held); one is blank
     * while fewer closes than its length are held, and all are when none is.
     */
    static TradeReviewer.Emas emasBefore(List<DailyBar> bars, LocalDate day) {
        int n = 0;
        double e10 = 0;
        double e20 = 0;
        double e50 = 0;
        for (DailyBar bar : bars) {
            if (!bar.date().isBefore(day)) {
                break;
            }
            double c = bar.close();
            if (n == 0) {
                e10 = e20 = e50 = c;
            } else {
                e10 += (c - e10) * 2 / 11;
                e20 += (c - e20) * 2 / 21;
                e50 += (c - e50) * 2 / 51;
            }
            n++;
        }
        if (n == 0) {
            return null;
        }
        return new TradeReviewer.Emas(n >= 10 ? e10 : null, n >= 20 ? e20 : null, n >= 50 ? e50 : null);
    }
}
