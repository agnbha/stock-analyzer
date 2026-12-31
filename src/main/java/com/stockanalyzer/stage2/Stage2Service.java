package com.stockanalyzer.stage2;

import com.stockanalyzer.canslim.DailyBar;
import com.stockanalyzer.store.DailyBarRepository;
import com.stockanalyzer.store.Stage2Repository;
import com.stockanalyzer.store.WedgePopRepository;
import com.stockanalyzer.util.MarketClock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The Stage 2 scan: of every stock that trades enough (the stocks the Wedge Pop scan reads, by the CAN SLIM market
 * scan's tests), the ones in the top {@code top} by MDT and by MDT30 whose close is at or above the 10-day EMA, the 10 at
 * or above the 20 and the 20 above the 50. Each is stored with where it stands: a pullback to an EMA (the buy point),
 * near the 10-day EMA, or extended. Reads only the daily bars held.
 *
 * <p>Each session read is a run of its own, keyed by the session, so the page can mark the pullbacks of the sessions
 * before. {@code backfill} reads the sessions before the latest that are not stored yet.
 */
public final class Stage2Service {

    private static final Logger log = LoggerFactory.getLogger(Stage2Service.class);
    private static final int TURNOVER_WINDOW = 50;

    /**
     * @param minSessions  fewest daily bars to be read
     * @param minPrice     lowest last close, in rupees
     * @param minTurnover  lowest average daily value traded (close x volume) over the last 50 sessions, in rupees
     * @param maxStaleDays how long before the session read a stock's last bar may be before it counts as suspended
     * @param top          how many of the highest MDTs, and of the highest MDT30s, a Stage 2 stock is among
     * @param touchPct     how far above an EMA (%) the day's low may stay and still count as reaching it
     * @param nearPct      how far above the 10-day EMA (%) a close is near it
     * @param keepRuns     how many sessions' runs to keep
     */
    public record Settings(String segment, int minSessions, double minPrice, double minTurnover, int maxStaleDays,
                           int top, double touchPct, double nearPct, int keepRuns) {
    }

    /** What one scan found: the latest session's Stage 2 stocks by symbol, and how many earlier sessions it read. */
    public record Summary(LocalDate asOf, int listed, int ranked, Map<String, Stage2Reading> members,
                          int sessionsBackfilled) {

        public int count(Stage2Signal signal) {
            return (int) members.values().stream().filter(r -> r.signal() == signal).count();
        }
    }

    private final Stage2Repository repository;
    private final WedgePopRepository listings;
    private final DailyBarRepository dailyBars;
    private final MarketClock marketClock;
    private final Clock clock;
    private final Settings settings;

    public Stage2Service(Stage2Repository repository, WedgePopRepository listings, DailyBarRepository dailyBars,
                         MarketClock marketClock, Clock clock, Settings settings) {
        this.repository = repository;
        this.listings = listings;
        this.dailyBars = dailyBars;
        this.marketClock = marketClock;
        this.clock = clock;
        this.settings = settings;
    }

    /**
     * Reads the latest complete session, and the {@code backfill} sessions before it that are not stored yet.
     */
    public Summary scan(int backfill) {
        LocalDateTime now = LocalDateTime.now(clock.withZone(marketClock.zone()));
        // Today's bar is half a day until the close: its low and close would read a pullback that is not over.
        LocalDate lastComplete = now.toLocalTime().isBefore(marketClock.sessionClose())
                ? now.toLocalDate().minusDays(1) : now.toLocalDate();

        Map<Long, List<DailyBar>> usable = new LinkedHashMap<>();
        Map<Long, String> symbols = new LinkedHashMap<>();
        TreeSet<LocalDate> sessions = new TreeSet<>();
        for (WedgePopRepository.Listing listing : listings.listings(settings.segment())) {
            List<DailyBar> bars = dailyBars.find(listing.instrumentId()).stream()
                    .filter(bar -> bar.close() > 0 && bar.high() > 0 && bar.low() > 0)
                    .filter(bar -> !bar.date().isAfter(lastComplete))
                    .toList();
            if (bars.isEmpty()) {
                continue;
            }
            usable.put(listing.instrumentId(), bars);
            symbols.put(listing.instrumentId(), listing.symbol());
            bars.subList(Math.max(0, bars.size() - backfill - 1), bars.size()).forEach(bar -> sessions.add(bar.date()));
        }
        if (sessions.isEmpty()) {
            log.info("Stage 2: no daily bars to read");
            return new Summary(null, 0, 0, Map.of(), 0);
        }
        LocalDate latest = sessions.last();
        List<LocalDate> days = new ArrayList<>(sessions.descendingSet().stream().limit(backfill + 1L).toList());
        Set<LocalDate> stored = repository.sessionsStored();
        int backfilled = 0;
        Summary summary = null;
        for (LocalDate day : days.reversed()) {
            boolean isLatest = day.equals(latest);
            if (!isLatest && stored.contains(day)) {
                continue;
            }
            Map<Long, Stage2Reading> members = new LinkedHashMap<>();
            int ranked = read(usable, day, members);
            repository.save(clock.instant().getEpochSecond(), day, ranked, members, settings.keepRuns());
            if (isLatest) {
                Map<String, Stage2Reading> bySymbol = new LinkedHashMap<>();
                members.forEach((id, reading) -> bySymbol.put(symbols.get(id), reading));
                summary = new Summary(day, usable.size(), ranked, bySymbol, backfilled);
            } else {
                backfilled++;
            }
        }
        log.info("Stage 2 as of {}: {} ranked, {} in Stage 2 ({} earlier sessions read)", latest, summary.ranked(),
                summary.members().size(), backfilled);
        return new Summary(summary.asOf(), summary.listed(), summary.ranked(), summary.members(), backfilled);
    }

    /** The Stage 2 stocks as of one session, into {@code members}; returns how many stocks were ranked. */
    int read(Map<Long, List<DailyBar>> usable, LocalDate day, Map<Long, Stage2Reading> members) {
        Map<Long, Stage2Analyzer.Measures> measured = new LinkedHashMap<>();
        for (Map.Entry<Long, List<DailyBar>> entry : usable.entrySet()) {
            List<DailyBar> bars = upTo(entry.getValue(), day);
            if (bars.isEmpty() || !readable(bars, day)) {
                continue;
            }
            Stage2Analyzer.Measures m = Stage2Analyzer.measure(bars);
            if (m != null && m.mdt() != null && m.mdt30() != null) {
                measured.put(entry.getKey(), m);
            }
        }
        Map<Long, Integer> mdtRank = ranks(measured, Stage2Analyzer.Measures::mdt);
        Map<Long, Integer> mdt30Rank = ranks(measured, Stage2Analyzer.Measures::mdt30);
        for (Map.Entry<Long, Stage2Analyzer.Measures> entry : measured.entrySet()) {
            long id = entry.getKey();
            Stage2Analyzer.Measures m = entry.getValue();
            if (mdtRank.get(id) <= settings.top() && mdt30Rank.get(id) <= settings.top() && m.stacked()) {
                members.put(id, new Stage2Reading(m, mdtRank.get(id), mdt30Rank.get(id),
                        Stage2Analyzer.standing(m, settings.touchPct(), settings.nearPct())));
            }
        }
        return measured.size();
    }

    /** Each stock's rank by the value, 1 the highest; stocks level on it share the better rank. */
    static Map<Long, Integer> ranks(Map<Long, Stage2Analyzer.Measures> measured,
                                    java.util.function.Function<Stage2Analyzer.Measures, Double> value) {
        List<Map.Entry<Long, Stage2Analyzer.Measures>> sorted = new ArrayList<>(measured.entrySet());
        sorted.sort(Comparator.comparing((Map.Entry<Long, Stage2Analyzer.Measures> e) -> value.apply(e.getValue()))
                .reversed());
        Map<Long, Integer> ranks = new TreeMap<>();
        for (int i = 0; i < sorted.size(); i++) {
            double v = value.apply(sorted.get(i).getValue());
            int rank = i > 0 && value.apply(sorted.get(i - 1).getValue()) == v
                    ? ranks.get(sorted.get(i - 1).getKey()) : i + 1;
            ranks.put(sorted.get(i).getKey(), rank);
        }
        return ranks;
    }

    /** The bars up to and including the day. */
    private static List<DailyBar> upTo(List<DailyBar> bars, LocalDate day) {
        int lo = 0;
        int hi = bars.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (bars.get(mid).date().isAfter(day)) {
                hi = mid;
            } else {
                lo = mid + 1;
            }
        }
        return bars.subList(0, lo);
    }

    /** Whether a stock trades enough to be read as of the day: the Wedge Pop scan's tests. */
    private boolean readable(List<DailyBar> bars, LocalDate day) {
        if (bars.size() < settings.minSessions()) {
            return false;
        }
        DailyBar last = bars.getLast();
        if (last.date().isBefore(day.minusDays(settings.maxStaleDays())) || last.close() < settings.minPrice()) {
            return false;
        }
        double turnover = bars.subList(Math.max(0, bars.size() - TURNOVER_WINDOW), bars.size()).stream()
                .mapToDouble(bar -> bar.close() * bar.volume()).average().orElse(0);
        return turnover >= settings.minTurnover();
    }
}
