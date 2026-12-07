package com.stockanalyzer.store;

import com.stockanalyzer.announcements.Announcement;
import com.stockanalyzer.announcements.AnnouncementMarker.Marker;
import com.stockanalyzer.announcements.NseListedCompaniesClient.Listing;
import com.stockanalyzer.canslim.GrowwInstrumentCatalog.BseEquity;

import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * The corporate announcements of listed companies from NSE's and BSE's feeds, each with its green or red mark; a log of
 * each feed's reads; NSE's lists of listed companies and BSE's list of equity shares, which give each filing its symbol;
 * and which BSE filings are copies of NSE ones.
 */
public interface AnnouncementRepository {

    /** Stores the announcements not held yet, as fetched at {@code nowEpoch}; returns how many were new. */
    int save(List<Marked> announcements, long nowEpoch);

    /** When the exchange's feed (NSE or BSE) was last read, epoch seconds; null before the first read. */
    Long lastReadAt(String exchange);

    /**
     * Logs a read of an exchange's feed (reads older than 30 days are let go).
     *
     * @param oldestAt the oldest item's time, null for an empty feed
     * @param newestAt the newest item's time, null for an empty feed
     */
    void recordRead(String exchange, long readAt, int inFeed, int kept, int added, Long oldestAt, Long newestAt);

    /**
     * Marks every announcement held again, from its subject and the exchange's line; for when the rules change. Returns
     * how many marks changed.
     */
    int remark(BiFunction<String, String, Marker> marker);

    /** NSE's lists of listed companies as last read; empty before the first read. */
    List<Listing> listings();

    /** When the lists held were read, epoch seconds; 0 when none are held. */
    long listingsFetchedAt();

    /** Replaces the lists held with those just read. */
    void replaceListings(List<Listing> listings, long nowEpoch);

    /**
     * Gives each announcement held without a symbol the symbol {@code symbolOf} finds for its company, where it finds
     * one; returns how many were given one.
     */
    int matchSymbols(Function<String, String> symbolOf);

    /** BSE's list of equity shares as last read; empty before the first read. */
    List<BseEquity> bseEquities();

    /** When the list held was read, epoch seconds; 0 when none is held. */
    long bseEquitiesFetchedAt();

    /** Replaces BSE's list held with the one just read. */
    void replaceBseEquities(List<BseEquity> equities, long nowEpoch);

    /**
     * Pairs each BSE filing made since {@code sinceEpoch} with the NSE filing it is a copy of, if any ({@link
     * com.stockanalyzer.announcements.Twins}), replacing the pairs held for them; returns how many are paired.
     */
    int pairTwins(long sinceEpoch, long windowSeconds);

    /** An announcement with its mark. */
    record Marked(Announcement announcement, Marker marker) {
    }
}
