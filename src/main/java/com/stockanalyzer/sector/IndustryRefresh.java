package com.stockanalyzer.sector;

import com.stockanalyzer.canslim.MarketListing;
import com.stockanalyzer.client.TokenBucketRateLimiter.Sleeper;
import com.stockanalyzer.sector.NseQuoteClient.Classification;
import com.stockanalyzer.store.IndustryRepository;
import com.stockanalyzer.store.InstrumentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;

/**
 * Asks NSE for the industry classification of every NSE-listed stock (the main boards, as the whole-market scan lists
 * them) whose classification is missing or older than a given age, one stock at a time and slowly: NSE publishes no
 * rate limit for its site and turns away clients that hurry, so there is a pause between requests, a longer one after a
 * refusal before the same stock is asked again, and the run stops after a few refusals in a row, leaving the rest for
 * the next. What is not due is not asked,
 * so a run that stopped, or a new listing, is picked up by the next run, and a month's run asks each stock once.
 *
 * <p>The sector NSE names is matched to the 22 of the {@link SectorCatalog}; a company's sector on the pages is NSE's
 * when it has one, and screener.in's otherwise ({@code v_instrument_sector}).
 */
public final class IndustryRefresh {

    private static final Logger log = LoggerFactory.getLogger(IndustryRefresh.class);

    /**
     * @param due        the stocks that were due, the limit aside
     * @param asked      how many of them NSE answered before the run ended
     * @param classified answered with a classification
     * @param none       NSE had none for (an unknown symbol, or no sector)
     * @param refused    requests NSE refused or that did not reach it; the stock is asked again after a longer pause
     * @param stopped    whether the run gave up after refusals in a row, leaving stocks due
     * @param unmatched  sector names NSE gave that match none of the 22
     */
    public record Result(int due, int asked, int classified, int none, int refused, boolean stopped,
                         Set<String> unmatched) {
    }

    /**
     * How the run paces itself.
     *
     * @param pause            between two requests
     * @param backoff          after a refusal, before the next request
     * @param maxRefusedInARow refusals in a row after which the run stops
     */
    public record Pace(Duration pause, Duration backoff, int maxRefusedInARow) {
    }

    @FunctionalInterface
    public interface Quotes {
        Optional<Classification> classification(String symbol, String series);
    }

    private final Supplier<List<MarketListing>> listings;
    private final Quotes quotes;
    private final InstrumentRepository instruments;
    private final IndustryRepository repository;
    private final SectorCatalog catalog;
    private final Clock clock;
    private final Pace pace;
    private final Sleeper sleeper;

    public IndustryRefresh(Supplier<List<MarketListing>> listings, Quotes quotes, InstrumentRepository instruments,
                           IndustryRepository repository, SectorCatalog catalog, Clock clock, Pace pace,
                           Sleeper sleeper) {
        this.listings = listings;
        this.quotes = quotes;
        this.instruments = instruments;
        this.repository = repository;
        this.catalog = catalog;
        this.clock = clock;
        this.pace = pace;
        this.sleeper = sleeper;
    }

    /**
     * @param maxAgeDays a classification asked for this many days ago or more is asked again
     * @param limit      the most stocks to ask this run (0: no limit)
     */
    public Result refresh(int maxAgeDays, int limit) {
        long now = clock.instant().getEpochSecond();
        long dueBefore = now - maxAgeDays * 86_400L;
        Map<Long, Long> checked = repository.checkedAt();
        record Due(MarketListing listing, long instrumentId, long checkedAt) {
        }
        List<Due> due = new ArrayList<>();
        for (MarketListing listing : listings.get()) {
            if (!listing.exchange().equals("NSE")) {
                continue;
            }
            long id = instruments.findOrCreate(listing.symbol(), "NSE", "CASH");
            long at = checked.getOrDefault(id, 0L);
            if (at <= dueBefore) {
                due.add(new Due(listing, id, at));
            }
        }
        // Never asked first, then the longest ago, so a run cut short leaves the freshest for later.
        due.sort(Comparator.comparingLong(Due::checkedAt).thenComparing(d -> d.listing().symbol()));
        int allDue = due.size();
        if (limit > 0 && due.size() > limit) {
            due = due.subList(0, limit);
        }
        log.info("NSE industries: {} stocks due (asked {} days ago or more, or never), {} this run, one every {} ms",
                allDue, maxAgeDays, due.size(), pace.pause().toMillis());

        int requests = 0;
        int asked = 0;
        int classified = 0;
        int none = 0;
        int refused = 0;
        int refusedInARow = 0;
        boolean stopped = false;
        Set<String> unmatched = new TreeSet<>();
        while (asked < due.size()) {
            Due stock = due.get(asked);
            if (requests > 0) {
                sleeper.sleepMillis((refusedInARow > 0 ? pace.backoff() : pace.pause()).toMillis());
            }
            requests++;
            Optional<Classification> answer;
            try {
                answer = quotes.classification(stock.listing().symbol(), stock.listing().series());
            } catch (NseQuoteClient.RefusedException e) {
                refused++;
                refusedInARow++;
                log.warn("NSE industries: {} not read ({} in a row): {}", stock.listing().symbol(), refusedInARow,
                        e.getMessage());
                if (refusedInARow >= pace.maxRefusedInARow()) {
                    stopped = true;
                    log.warn("NSE industries: stopping after {} refusals in a row; {} stocks left for the next run",
                            refusedInARow, allDue - asked);
                    break;
                }
                continue; // the same stock again, after the longer pause
            }
            refusedInARow = 0;
            asked++;
            long at = clock.instant().getEpochSecond();
            if (answer.isPresent()) {
                Classification classification = answer.get();
                Optional<SectorCatalog.Sector> sector = catalog.byName(classification.sector());
                if (sector.isEmpty() && classification.sector() != null) {
                    unmatched.add(classification.sector());
                }
                repository.save(stock.instrumentId(), classification, sector.map(SectorCatalog.Sector::code)
                        .orElse(null), at);
                classified++;
            } else {
                repository.save(stock.instrumentId(), null, null, at);
                none++;
            }
            if (asked % 100 == 0) {
                log.info("NSE industries: {} of {} read ({} classified, {} none, {} refused)", asked, due.size(),
                        classified, none, refused);
            }
        }
        if (!unmatched.isEmpty()) {
            log.warn("NSE industries: sectors that match none of the 22: {}", unmatched);
        }
        return new Result(allDue, asked, classified, none, refused, stopped, unmatched);
    }
}
