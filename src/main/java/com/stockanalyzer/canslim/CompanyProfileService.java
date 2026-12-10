package com.stockanalyzer.canslim;

import com.stockanalyzer.model.Instrument;
import com.stockanalyzer.store.CompanyProfileRepository;
import com.stockanalyzer.store.InstrumentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Keeps the company profiles the Candles and Calls page shows up to date from screener.in.
 *
 * <p>A page is read again when its copy is older than the refresh period, never-read companies first and
 * then the oldest, and at most a page budget a run: screener.in answers a burst of quick reads with 429, so
 * the pages are read one at a time (see {@link ScreenerCompanyClient}) and a nightly run takes a few, which
 * turns a week's worth of companies over a week. Anything left over is simply picked up next time.
 *
 * <p>Two tiers. The symbols in {@code symbols.txt} are the ones watched closely, and are read first by a
 * hand-run {@code profiles} ({@link #refresh}). Every other instrument the database knows, the whole market's daily bars and any stock
 * traded outside the list, is read on a much slower round, a few pages a run so that a throttle only delays
 * it ({@link #refreshUntracked}); a stock you have traded comes ahead of the rest, because those are the ones
 * opened on the page.
 *
 * <p>The evening batch no longer runs any of this. The bulk read is {@link #sweep}, run every weekday by
 * {@code com.stockanalyzer.sweep} (and by hand) through {@code ops/bin/screener-sweep.sh}.
 */
public final class CompanyProfileService {

    private static final Logger log = LoggerFactory.getLogger(CompanyProfileService.class);
    private static final String BSE = "BSE";
    /**
     * The evening run starts at about the same time each night but reaches a company a little earlier or later than
     * the night before. A copy this close to its refresh period counts as due, so a page read last night is read
     * again tonight rather than every other night.
     */
    private static final long NIGHTLY_SLACK_SECONDS = 6 * 3_600L;

    private final CompanyFundamentalsClient client;
    private final CompanyProfileRepository profiles;
    private final InstrumentRepository instruments;
    private final Clock clock;
    private final String exchange;
    private final String segment;
    private final Function<String, String> bseScripCode;

    public CompanyProfileService(CompanyFundamentalsClient client, CompanyProfileRepository profiles,
                                 InstrumentRepository instruments, Clock clock, String exchange, String segment) {
        this(client, profiles, instruments, clock, exchange, segment, symbol -> null);
    }

    /**
     * @param bseScripCode a BSE-only listing's BSE symbol to its scrip code, or null for one without: screener.in files
     *                     those companies under the code, so the sweep asks for the page by it
     */
    public CompanyProfileService(CompanyFundamentalsClient client, CompanyProfileRepository profiles,
                                 InstrumentRepository instruments, Clock clock, String exchange, String segment,
                                 Function<String, String> bseScripCode) {
        this.bseScripCode = bseScripCode;
        this.client = client;
        this.profiles = profiles;
        this.instruments = instruments;
        this.clock = clock;
        this.exchange = exchange;
        this.segment = segment;
    }

    /**
     * @param fetched        companies whose page was read and stored
     * @param withoutProfile companies whose page was read and had nothing on them (an ETF)
     * @param notAttempted   companies that were due but over the page budget, or after a stop
     * @param stoppedBy      why the run ended early (a rate limit, an outage), or null
     */
    public record Result(int fetched, int withoutProfile, int notAttempted, String stoppedBy) {
    }

    /**
     * @param maxPages        the most pages to read this run; zero or less means every company that is due
     * @param staleAfterSeconds how old a copy may be before it is read again
     * @param force           read every company named, however fresh its copy
     */
    public Result refresh(List<String> symbols, int maxPages, long staleAfterSeconds, boolean force) {
        long now = clock.instant().getEpochSecond();
        List<Candidate> candidates = new ArrayList<>();
        for (String symbol : symbols) {
            candidates.add(new Candidate(symbol, instruments.findOrCreate(symbol, exchange, segment)));
        }
        return read(due(candidates, staleAfterSeconds, force, now), maxPages, now);
    }

    /**
     * The slow round over everything {@code symbols.txt} does not name: every instrument of this exchange and
     * segment the database holds, read when its copy is older than {@code staleAfterSeconds} (months, not days).
     * Stocks in {@code traded} come first, then never-read ones, then the oldest, all within one page budget.
     *
     * @param tracked         the symbols that have their own, faster round; left alone here
     * @param traded          symbols with a trade on record, read ahead of the rest
     * @param maxPages        the most pages to read this run; zero or less means every instrument that is due
     */
    public Result refreshUntracked(Collection<String> tracked, Collection<String> traded, int maxPages,
                                   long staleAfterSeconds) {
        long now = clock.instant().getEpochSecond();
        Set<String> skip = upperCase(tracked);
        Set<String> mine = upperCase(traded);
        List<Candidate> ahead = new ArrayList<>();
        List<Candidate> rest = new ArrayList<>();
        for (Instrument instrument : instruments.findAll()) {
            if (!exchange.equals(instrument.exchange()) || !segment.equals(instrument.segment())
                    || skip.contains(instrument.symbol().toUpperCase(Locale.ROOT))) {
                continue;
            }
            Candidate candidate = new Candidate(instrument.symbol(), instrument.id());
            (mine.contains(instrument.symbol().toUpperCase(Locale.ROOT)) ? ahead : rest).add(candidate);
        }
        List<Due> ordered = new ArrayList<>(due(ahead, staleAfterSeconds, false, now));
        ordered.addAll(due(rest, staleAfterSeconds, false, now));
        return read(ordered, maxPages, now);
    }

    /**
     * One turn of a rotation over every instrument of this exchange and segment the database holds, for a manual or
     * scripted bulk read: the next {@code maxPages} companies in line, however fresh their copy.
     *
     * <p>The line is the order of last reads, never-read companies first and then the oldest copy, so a company just
     * read goes to the back and is not asked about again until every other one has had its turn, however many runs
     * that takes. Among the never-read, stocks in {@code traded} come first (they are the ones opened on the page);
     * after that the order is alphabetical, so the same database always gives the same line. Listings on BSE alone are
     * in the line too, asked for by their BSE scrip code. Pages that held
     * nothing (an ETF) count as read, so they rotate too. A refusal ends the turn; the company it refused is
     * still at the front of the line next time.
     *
     * @param traded   symbols with a trade on record, read ahead of the other never-read ones
     * @param maxPages the most pages to read; must be at least one, since the whole market is thousands of pages
     * @return the counts of a run; {@code notAttempted} is the rest of the line, not a leftover budget
     */
    public Result sweep(Collection<String> traded, int maxPages) {
        if (maxPages < 1) {
            throw new IllegalArgumentException("A sweep needs a page budget of at least one, got " + maxPages);
        }
        long now = clock.instant().getEpochSecond();
        Set<String> mine = upperCase(traded);
        List<Due> line = new ArrayList<>();
        for (Instrument instrument : instruments.findAll()) {
            if (exchange.equals(instrument.exchange()) && segment.equals(instrument.segment())) {
                line.add(new Due(instrument.symbol(), instrument.id(), profiles.fetchedAt(instrument.id()).orElse(0L),
                        instrument.symbol()));
            } else if (BSE.equals(instrument.exchange()) && segment.equals(instrument.segment())) {
                // A listing on BSE alone: its page is under its BSE scrip code. One the code list lacks has no page to ask for.
                String code = bseScripCode.apply(instrument.symbol());
                if (code != null && !code.isBlank()) {
                    line.add(new Due(instrument.symbol(), instrument.id(),
                            profiles.fetchedAt(instrument.id()).orElse(0L), code));
                }
            }
        }
        line.sort(Comparator.comparingLong(Due::fetchedAt)
                .thenComparing((Due due) -> !mine.contains(due.symbol().toUpperCase(Locale.ROOT)))
                .thenComparing(Due::symbol));
        return read(line, maxPages, now);
    }

    private record Candidate(String symbol, long instrumentId) {
    }

    /** {@code page} is what screener.in is asked for: the symbol, or a BSE-only listing's scrip code. */
    private record Due(String symbol, long instrumentId, long fetchedAt, String page) {
    }

    /** The candidates whose copy is stale (within the nightly slack), never-read ones first and then the oldest. */
    private List<Due> due(List<Candidate> candidates, long staleAfterSeconds, boolean force, long now) {
        List<Due> due = new ArrayList<>();
        long threshold = staleAfterSeconds - Math.min(NIGHTLY_SLACK_SECONDS, staleAfterSeconds / 4);
        for (Candidate candidate : candidates) {
            long fetchedAt = profiles.fetchedAt(candidate.instrumentId()).orElse(0L);
            if (force || fetchedAt == 0 || now - fetchedAt >= threshold) {
                due.add(new Due(candidate.symbol(), candidate.instrumentId(), fetchedAt, candidate.symbol()));
            }
        }
        due.sort(Comparator.comparingLong(Due::fetchedAt).thenComparing(Due::symbol));
        return due;
    }

    /** Reads the first {@code maxPages} of an ordered list one at a time, until a refusal stops the run. */
    private Result read(List<Due> due, int maxPages, long now) {
        int budget = maxPages <= 0 ? due.size() : Math.min(maxPages, due.size());
        int fetched = 0;
        int empty = 0;
        int attempted = 0;
        String stoppedBy = null;
        for (Due company : due.subList(0, budget)) {
            try {
                Optional<CompanyProfile> profile = client.fetchProfile(company.page());
                if (profile.isPresent()) {
                    profiles.save(company.instrumentId(), profile.get(), now);
                    fetched++;
                } else {
                    profiles.saveEmpty(company.instrumentId(), now);
                    empty++;
                }
                attempted++;
            } catch (ScreenerException e) {
                stoppedBy = e.getMessage();
                log.warn("Company profiles stopped at {}: {}", company.symbol(), stoppedBy);
                break;
            }
        }
        return new Result(fetched, empty, due.size() - attempted, stoppedBy);
    }

    private static Set<String> upperCase(Collection<String> symbols) {
        Set<String> upper = new HashSet<>();
        symbols.forEach(symbol -> upper.add(symbol.toUpperCase(Locale.ROOT)));
        return upper;
    }
}
