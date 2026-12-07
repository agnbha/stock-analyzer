package com.stockanalyzer.announcements;

import com.stockanalyzer.announcements.NseAnnouncementFeed.Item;
import com.stockanalyzer.announcements.NseListedCompaniesClient.Listing;
import com.stockanalyzer.markets.MarketDataException;
import com.stockanalyzer.store.AnnouncementRepository;
import com.stockanalyzer.store.AnnouncementRepository.Marked;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Keeps the corporate announcements of NSE-listed companies from NSE's announcements feed, which holds only the latest
 * filings: every read stores what it has not seen, so the page fills from the first read on, and reads must come often
 * enough that nothing leaves the feed unread in between (every 15 minutes, by ops/bin/announcements.sh).
 *
 * <p>The feed names issuers, not symbols. A filing is a listed company's when its name is on NSE's lists of listed
 * companies (or NSE's line starts with a listed symbol); funds' NAV notices, most of the feed, are left out. A filing
 * whose name is on neither list (a company listed that morning, before the lists are read again; a trust or a
 * debt-only issuer) is kept without a symbol and matched when the lists are next read, every
 * {@code listsMaxAge}.
 */
public final class AnnouncementPoller {

    private static final Logger log = LoggerFactory.getLogger(AnnouncementPoller.class);
    /** The funds' daily notices, a few hundred a day, none of them a listed company's. */
    static final String FUND_NAV = "declaration of nav";

    /**
     * @param inFeed    items in the feed
     * @param kept      of them, the ones kept (all but the funds' NAV notices)
     * @param added     of those, the ones not held before
     * @param unmatched of those kept, the ones whose company is not on NSE's lists
     * @param listsRead whether NSE's lists of listed companies were read on this run
     */
    public record Result(int inFeed, int kept, int added, int unmatched, boolean listsRead) {
    }

    @FunctionalInterface
    public interface Feed {
        List<Item> read();
    }

    @FunctionalInterface
    public interface Lists {
        List<Listing> read();
    }

    private final Feed feed;
    private final Lists lists;
    private final AnnouncementRepository repository;
    private final AnnouncementMarker marker;
    private final Clock clock;
    private final Duration listsMaxAge;

    public AnnouncementPoller(Feed feed, Lists lists, AnnouncementRepository repository, AnnouncementMarker marker,
                              Clock clock, Duration listsMaxAge) {
        this.feed = feed;
        this.lists = lists;
        this.repository = repository;
        this.marker = marker;
        this.clock = clock;
        this.listsMaxAge = listsMaxAge;
    }

    /** Reads the feed once and stores what is new; a feed that cannot be read throws {@link MarketDataException}. */
    public Result poll() {
        long now = clock.instant().getEpochSecond();
        boolean listsRead = readListsIfDue(now);
        Function<Item, String> symbolOf = symbols(repository.listings());

        List<Item> items = feed.read();
        List<Marked> kept = new ArrayList<>();
        int unmatched = 0;
        for (Item item : items) {
            if (item.category().toLowerCase(Locale.ROOT).equals(FUND_NAV)) {
                continue;
            }
            String symbol = symbolOf.apply(item);
            if (symbol == null) {
                unmatched++;
            }
            kept.add(new Marked(new Announcement(item.id(), "NSE", symbol, item.company(), item.category(),
                    item.announcedAt(), item.text(), item.fileUrl()), marker.mark(item.category(), item.text())));
        }
        int added = repository.save(kept, now);
        Long oldest = items.stream().map(Item::announcedAt).min(Long::compare).orElse(null);
        Long newest = items.stream().map(Item::announcedAt).max(Long::compare).orElse(null);
        Long lastRead = repository.lastReadAt("NSE");
        repository.recordRead("NSE", now, items.size(), kept.size(), added, oldest, newest);
        log.info("NSE announcements feed: {} items from {} to {}; {} kept, {} new, {} not on NSE's lists",
                items.size(), oldest == null ? "-" : Instant.ofEpochSecond(oldest),
                newest == null ? "-" : Instant.ofEpochSecond(newest), kept.size(), added, unmatched);
        if (lastRead != null && oldest != null && oldest > lastRead) {
            // The feed now starts after the last read: anything filed in between and gone from it was not seen.
            log.warn("NSE announcements feed: its oldest item ({}) is after the last read ({}); filings in between may "
                    + "be missing", Instant.ofEpochSecond(oldest), Instant.ofEpochSecond(lastRead));
        }
        return new Result(items.size(), kept.size(), added, unmatched, listsRead);
    }

    /**
     * Reads NSE's lists when those held are older than {@code listsMaxAge}, then gives a symbol to every filing held
     * without one whose company the lists now name. A failed read keeps the lists held, unless there are none.
     */
    private boolean readListsIfDue(long now) {
        long fetchedAt = repository.listingsFetchedAt();
        if (fetchedAt > 0 && now - fetchedAt < listsMaxAge.toSeconds()) {
            return false;
        }
        try {
            List<Listing> listings = lists.read();
            repository.replaceListings(listings, now);
            Function<Item, String> symbolOf = symbols(listings);
            int matched = repository.matchSymbols(company -> symbolOf.apply(
                    new Item(null, company, null, "", 0, null, null)));
            log.info("NSE's lists of listed companies: {} listings; {} filings held without a symbol now have one",
                    listings.size(), matched);
            return true;
        } catch (MarketDataException e) {
            if (fetchedAt == 0) {
                throw e;
            }
            log.warn("NSE's lists of listed companies not read; keeping those of {}: {}",
                    Instant.ofEpochSecond(fetchedAt), e.getMessage());
            return false;
        }
    }

    /**
     * A filing's symbol: the one NSE starts its line with when that is listed, else the one its company's name is
     * listed under. A name some companies share across symbols (a DVR line beside the ordinary shares) takes the
     * ordinary shares': no DVR in the symbol, then the shortest.
     */
    static Function<Item, String> symbols(List<Listing> listings) {
        Set<String> listed = new HashSet<>();
        Map<String, List<String>> byName = new HashMap<>();
        for (Listing l : listings) {
            listed.add(l.symbol());
            byName.computeIfAbsent(name(l.name()), k -> new ArrayList<>()).add(l.symbol());
        }
        Map<String, String> chosen = byName.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey,
                e -> e.getValue().stream().min(Comparator.<String, Boolean>comparing(s -> s.contains("DVR"))
                        .thenComparingInt(String::length).thenComparing(Comparator.naturalOrder())).orElseThrow()));
        return item -> {
            if (item.symbolHint() != null && listed.contains(item.symbolHint())) {
                return item.symbolHint();
            }
            return chosen.get(name(item.company()));
        };
    }

    /** A company's name as compared: case and runs of spaces do not count. */
    static String name(String company) {
        return company == null ? "" : company.strip().replaceAll("\\s+", " ").toUpperCase(Locale.ROOT);
    }
}
