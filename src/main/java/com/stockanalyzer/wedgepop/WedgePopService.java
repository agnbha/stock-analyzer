package com.stockanalyzer.wedgepop;

import com.stockanalyzer.canslim.DailyBar;
import com.stockanalyzer.store.DailyBarRepository;
import com.stockanalyzer.store.WedgePopRepository;
import com.stockanalyzer.util.MarketClock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The Wedge Pop scan: reads every stock with daily bars - the CAN SLIM scan stores a year and more of them for every
 * listed equity each evening - and stores each one's reading. No broker and no website: the bars held are all it needs.
 *
 * <p>A stock that barely trades is left out, by the same tests the CAN SLIM scan ranks by (history, price, value
 * traded, a recent bar): a wedge in a stock that changes hands a few times a day is noise.
 */
public final class WedgePopService {

    private static final Logger log = LoggerFactory.getLogger(WedgePopService.class);
    private static final int TURNOVER_WINDOW = 50;

    /**
     * @param minSessions  fewest daily bars to be read
     * @param minPrice     lowest last close, in rupees
     * @param minTurnover  lowest average daily value traded (close x volume) over the last 50 sessions, in rupees
     * @param maxStaleDays how long before the newest bar held a stock's last bar may be before it counts as suspended
     * @param keepRuns     how many runs of signals to keep
     */
    public record Settings(String segment, int minSessions, double minPrice, double minTurnover, int maxStaleDays,
                           int keepRuns) {
    }

    /** What one scan found. */
    public record Summary(long runId, LocalDate asOf, int listed, int scanned, Map<String, Integer> leftOut,
                          Map<WedgePopSignal, Integer> signals, int recentPops,
                          Map<String, WedgePopReading> readings) {
    }

    private final WedgePopRepository repository;
    private final DailyBarRepository dailyBars;
    private final WedgePopAnalyzer analyzer;
    private final MarketClock marketClock;
    private final Clock clock;
    private final Settings settings;

    public WedgePopService(WedgePopRepository repository, DailyBarRepository dailyBars, WedgePopCriteria criteria,
                           MarketClock marketClock, Clock clock, Settings settings) {
        this.repository = repository;
        this.dailyBars = dailyBars;
        this.analyzer = new WedgePopAnalyzer(criteria);
        this.marketClock = marketClock;
        this.clock = clock;
        this.settings = settings;
    }

    public Summary scan() {
        List<WedgePopRepository.Listing> listings = repository.listings(settings.segment());
        LocalDateTime now = LocalDateTime.now(clock.withZone(marketClock.zone()));
        // Today's bar is half a day until the close: its volume would never pass for a pop, and its low could pass for one failing.
        LocalDate lastComplete = now.toLocalTime().isBefore(marketClock.sessionClose())
                ? now.toLocalDate().minusDays(1) : now.toLocalDate();

        Map<Long, List<DailyBar>> usable = new LinkedHashMap<>();
        Map<Long, String> symbols = new LinkedHashMap<>();
        LocalDate newest = null;
        for (WedgePopRepository.Listing listing : listings) {
            List<DailyBar> bars = dailyBars.find(listing.instrumentId()).stream()
                    .filter(bar -> bar.close() > 0 && bar.high() > 0 && bar.low() > 0)
                    .filter(bar -> !bar.date().isAfter(lastComplete))
                    .toList();
            if (bars.isEmpty()) {
                continue;
            }
            usable.put(listing.instrumentId(), bars);
            symbols.put(listing.instrumentId(), listing.symbol());
            if (newest == null || bars.getLast().date().isAfter(newest)) {
                newest = bars.getLast().date();
            }
        }

        Map<String, Integer> leftOut = new TreeMap<>();
        Map<Long, WedgePopReading> signals = new LinkedHashMap<>();
        Map<Long, List<WedgePop>> pops = new LinkedHashMap<>();
        Map<WedgePopSignal, Integer> counts = new TreeMap<>();
        Map<String, WedgePopReading> readings = new LinkedHashMap<>();
        Map<Long, WedgePopRepository.Averages> averages = new LinkedHashMap<>();
        int scanned = 0;
        int recentPops = 0;
        for (Map.Entry<Long, List<DailyBar>> entry : usable.entrySet()) {
            List<DailyBar> bars = entry.getValue();
            String why = leftOutBecause(bars, newest);
            if (why != null) {
                leftOut.merge(why, 1, Integer::sum);
                continue;
            }
            WedgePopReading reading;
            try {
                reading = analyzer.read(bars);
            } catch (RuntimeException e) {
                log.warn("Could not read the Wedge Pop of {}: {}", symbols.get(entry.getKey()), e.getMessage());
                continue;
            }
            if (reading == null) {
                leftOut.merge("short history", 1, Integer::sum);
                continue;
            }
            scanned++;
            averages.put(entry.getKey(), averages(bars));
            if (!reading.pops().isEmpty()) {
                pops.put(entry.getKey(), reading.pops());
            }
            if (reading.recentPop()) {
                recentPops++;
            }
            if (reading.signal() != WedgePopSignal.NONE) {
                signals.put(entry.getKey(), reading);
                counts.merge(reading.signal(), 1, Integer::sum);
                readings.put(symbols.get(entry.getKey()), reading);
            }
        }
        long runId = repository.save(clock.instant().getEpochSecond(), newest, scanned, signals, pops,
                settings.keepRuns());
        repository.replaceAverages(averages);
        log.info("Wedge Pop: {} stocks read, {} with something to show; left out {}", scanned, signals.size(), leftOut);
        return new Summary(runId, newest, usable.size(), scanned, leftOut, counts, recentPops, readings);
    }

    /** The close and its 10-, 20-, 50- and 200-day EMAs as of the last bar, as the Setups page reads them. */
    static WedgePopRepository.Averages averages(List<DailyBar> bars) {
        DailyBar last = bars.getLast();
        return new WedgePopRepository.Averages(last.date(), last.close(), ema(bars, 10), ema(bars, 20), ema(bars, 50),
                ema(bars, 200));
    }

    /** The EMA at the last bar, from the first close; null with fewer bars than its length. */
    private static Double ema(List<DailyBar> bars, int length) {
        return bars.size() < length ? null : WedgePopAnalyzer.ema(bars, length)[bars.size() - 1];
    }

    /** Why a stock is not read, or null when it is. */
    private String leftOutBecause(List<DailyBar> bars, LocalDate newest) {
        if (bars.size() < settings.minSessions()) {
            return "short history";
        }
        DailyBar last = bars.getLast();
        if (last.date().isBefore(newest.minusDays(settings.maxStaleDays()))) {
            return "stale prices";
        }
        if (last.close() < settings.minPrice()) {
            return "low price";
        }
        double turnover = bars.subList(Math.max(0, bars.size() - TURNOVER_WINDOW), bars.size()).stream()
                .mapToDouble(bar -> bar.close() * bar.volume()).average().orElse(0);
        if (turnover < settings.minTurnover()) {
            return "illiquid";
        }
        return null;
    }
}
