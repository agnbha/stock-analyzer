package com.stockanalyzer.announcements;

import com.stockanalyzer.announcements.BseAnnouncementFeed.Item;
import com.stockanalyzer.announcements.NseListedCompaniesClient.Listing;
import com.stockanalyzer.canslim.GrowwInstrumentCatalog.BseEquity;
import com.stockanalyzer.markets.MarketDataException;
import com.stockanalyzer.store.AnnouncementRepository;
import com.stockanalyzer.store.AnnouncementRepository.Marked;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Keeps the corporate announcements of BSE-listed companies from BSE's announcements feed, beside NSE's: the filings of
 * companies NSE does not list, and the ones a company on both files with BSE alone or that NSE's feed did not carry.
 *
 * <p>The feed names each filing's security by BSE scrip code. A code is a company's shares when Groww's instrument list
 * has it as an equity share on BSE (most of the feed is funds' units and bonds, left out); the filing then takes the
 * company's NSE symbol, found by ISIN, so both exchanges' filings sit under one symbol, or its BSE symbol when NSE does
 * not list it (unless that is an NSE company's symbol, when it is left out, as the whole-market scan leaves it out).
 * The list is read again every {@code listMaxAge}.
 *
 * <p>A company on both exchanges files each document with both. After each read, a BSE filing is paired with the NSE
 * filing it is a copy of ({@link Twins}), so the page lists it once, under NSE's subject and line.
 */
public final class BseAnnouncementPoller {

    private static final Logger log = LoggerFactory.getLogger(BseAnnouncementPoller.class);
    /** How far apart in time the two exchanges' copies of a filing may be put out. */
    static final Duration TWIN_WINDOW = Duration.ofMinutes(30);
    /** The filings paired again on every read, so a copy either exchange put out late still finds its twin. */
    static final Duration PAIRED_AGAIN = Duration.ofDays(2);

    /**
     * @param inFeed   items in the feed
     * @param kept     of them, the listed companies' filings
     * @param added    of those, the ones not held before
     * @param twins    BSE filings of the last two days that are copies of NSE filings held
     * @param listRead whether BSE's list of equity shares was read on this run
     */
    public record Result(int inFeed, int kept, int added, int twins, boolean listRead) {
    }

    @FunctionalInterface
    public interface Feed {
        List<Item> read();
    }

    @FunctionalInterface
    public interface Equities {
        List<BseEquity> read();
    }

    private final Feed feed;
    private final Equities equities;
    private final AnnouncementRepository repository;
    private final AnnouncementMarker marker;
    private final Clock clock;
    private final Duration listMaxAge;

    public BseAnnouncementPoller(Feed feed, Equities equities, AnnouncementRepository repository,
                                 AnnouncementMarker marker, Clock clock, Duration listMaxAge) {
        this.feed = feed;
        this.equities = equities;
        this.repository = repository;
        this.marker = marker;
        this.clock = clock;
        this.listMaxAge = listMaxAge;
    }

    /** Reads the feed once and stores what is new; a feed that cannot be read throws {@link MarketDataException}. */
    public Result poll() {
        long now = clock.instant().getEpochSecond();
        boolean listRead = readListIfDue(now);
        Map<String, String> symbolOf = symbols(repository.bseEquities(), repository.listings());

        List<Item> items = feed.read();
        List<Marked> kept = new ArrayList<>();
        for (Item item : items) {
            String symbol = symbolOf.get(item.scripCode());
            if (symbol == null) {
                continue;
            }
            String subject = BseSubject.of(item.headline());
            kept.add(new Marked(new Announcement(item.id(), "BSE", symbol, item.company(), subject, item.announcedAt(),
                    item.headline(), item.fileUrl()), marker.mark(subject, item.headline())));
        }
        int added = repository.save(kept, now);
        int twins = repository.pairTwins(now - PAIRED_AGAIN.toSeconds(), TWIN_WINDOW.toSeconds());
        Long oldest = items.stream().map(Item::announcedAt).min(Long::compare).orElse(null);
        Long newest = items.stream().map(Item::announcedAt).max(Long::compare).orElse(null);
        repository.recordRead("BSE", now, items.size(), kept.size(), added, oldest, newest);
        log.info("BSE announcements feed: {} items from {} to {}; {} listed companies' kept, {} new; {} of the last two "
                        + "days' are copies of NSE filings", items.size(),
                oldest == null ? "-" : Instant.ofEpochSecond(oldest), newest == null ? "-" : Instant.ofEpochSecond(newest),
                kept.size(), added, twins);
        return new Result(items.size(), kept.size(), added, twins, listRead);
    }

    /** Reads BSE's list of equity shares when the one held is older than {@code listMaxAge}; a failed read keeps it. */
    private boolean readListIfDue(long now) {
        long fetchedAt = repository.bseEquitiesFetchedAt();
        if (fetchedAt > 0 && now - fetchedAt < listMaxAge.toSeconds()) {
            return false;
        }
        try {
            List<BseEquity> read = equities.read();
            repository.replaceBseEquities(read, now);
            log.info("BSE's equity shares, from Groww's instrument list: {}, {} of them also on NSE", read.size(),
                    read.stream().filter(e -> e.nseSymbol() != null).count());
            return true;
        } catch (MarketDataException e) {
            if (fetchedAt == 0) {
                throw e;
            }
            log.warn("BSE's equity shares not read; keeping the list of {}: {}", Instant.ofEpochSecond(fetchedAt),
                    e.getMessage());
            return false;
        }
    }

    /**
     * Each BSE scrip code's symbol: the symbol NSE's own lists give its ISIN, else that of NSE's listing in Groww's list,
     * else its BSE symbol when no NSE company has that symbol. A code with none is left out of the map.
     */
    static Map<String, String> symbols(List<BseEquity> equities, List<Listing> nseListings) {
        Map<String, String> nseByIsin = new HashMap<>();
        Set<String> nseSymbols = new HashSet<>();
        for (Listing l : nseListings) {
            nseSymbols.add(l.symbol());
            if (l.isin() != null && !l.isin().isBlank()) {
                nseByIsin.putIfAbsent(l.isin(), l.symbol());
            }
        }
        for (BseEquity e : equities) {
            if (e.nseSymbol() != null) {
                nseSymbols.add(e.nseSymbol());
            }
        }
        Map<String, String> symbols = new HashMap<>();
        for (BseEquity e : equities) {
            String symbol = nseByIsin.get(e.isin());
            if (symbol == null) {
                symbol = e.nseSymbol();
            }
            if (symbol == null && !nseSymbols.contains(e.symbol())) {
                symbol = e.symbol();
            }
            if (symbol != null) {
                symbols.put(e.scripCode(), symbol);
            }
        }
        return symbols;
    }
}
