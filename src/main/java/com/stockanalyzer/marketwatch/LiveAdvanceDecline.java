package com.stockanalyzer.marketwatch;

import com.stockanalyzer.store.MarketWatchRepository;
import com.stockanalyzer.util.MarketClock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * The whole market's advances and declines while the session is on: at the start of every minute, the last price of
 * every stock the Market Watch page counts, against the close of the market's previous session, so the page can show
 * how many are up and how many down before the evening batch has the day's bars. A reading a minute is kept for the
 * day; once the evening batch has read the day's bars, the daily chart counts the day from them instead.
 *
 * <p>Each reading is timed by the clock, a couple of seconds into its minute, and the next one is timed again once it is
 * done, so the readings stay on the minute however long each takes (some 12 s for the whole market); a reading that
 * ran past the next minute's start leaves that minute out rather than reading twice in a row.
 *
 * <p>The stocks are those with a daily bar on the previous session: the main boards of NSE and BSE as the CAN SLIM scan
 * reads them (no SME listings), each against its own close that day. A stock with no price (BSE leaves out ones that
 * have not traded lately) is not counted; one that has not traded yet today stands at its previous close and counts as
 * unchanged. Each reading also counts the stocks 2% and 5% or more up and down, and keeps every stock's price
 * ({@code live_price}), for the page's moves by sector and industry before the evening batch has the day's bars, and
 * from those prices each index's reading ({@code index_live_breadth}), for the page's charts of an index picked.
 */
public final class LiveAdvanceDecline implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(LiveAdvanceDecline.class);

    /**
     * How far into its minute a reading starts: a timer that fires a little early or late still reads, and stores the
     * reading under, the minute it was meant for.
     */
    static final long OFFSET_MILLIS = 2_000;

    /** Last prices by exchange and symbol joined by an underscore ({@code NSE_RELIANCE}). */
    @FunctionalInterface
    public interface Prices {
        Map<String, Double> lastPrices(List<String> exchangeSymbols);
    }

    private final Prices prices;
    private final Predicate<LocalDate> tradingDay;
    private final MarketWatchRepository repository;
    private final MarketClock marketClock;
    private final Clock clock;
    private final String segment;
    private final int intervalSeconds;
    private final int keepSessions;
    private final ScheduledExecutorService scheduler;

    private LocalDate preparedFor;
    private Map<String, Double> previousCloses = Map.of();
    private int consecutiveFailures;

    /**
     * @param tradingDay      whether the exchange is open on a day: nothing is read on a holiday
     * @param intervalSeconds how often to read the market while the session is on, at whole multiples of it (60: at the
     *                        start of every minute); zero or less never starts it
     * @param keepSessions    how many sessions of minute readings to keep; older ones are dropped each morning
     */
    public LiveAdvanceDecline(Prices prices, Predicate<LocalDate> tradingDay, MarketWatchRepository repository,
                              MarketClock marketClock, Clock clock, String segment, int intervalSeconds,
                              int keepSessions) {
        this.prices = prices;
        this.tradingDay = tradingDay;
        this.repository = repository;
        this.marketClock = marketClock;
        this.clock = clock;
        this.segment = segment;
        this.intervalSeconds = intervalSeconds;
        this.keepSessions = keepSessions;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "live-advance-decline");
            thread.setDaemon(true);
            return thread;
        });
    }

    public void start() {
        if (intervalSeconds <= 0) {
            log.info("Live advances and declines are off (marketwatch.live.interval.seconds={})", intervalSeconds);
            return;
        }
        scheduleNext();
        log.info("Counting the market's advances and declines every {} s during the session, on the minute",
                intervalSeconds);
    }

    private void scheduleNext() {
        try {
            scheduler.schedule(() -> {
                runOnce();
                scheduleNext();
            }, millisToNextReading(clock.millis()), TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            // Closed: the daemon is stopping, and there are no more readings to take.
        }
    }

    /**
     * From {@code nowMillis} to the next reading's start: {@link #OFFSET_MILLIS} after the next whole multiple of the
     * interval (since 1970, so 60 s is each minute's start and 120 s every even minute), and never now itself.
     */
    long millisToNextReading(long nowMillis) {
        long interval = intervalSeconds * 1000L;
        long next = Math.floorDiv(nowMillis - OFFSET_MILLIS, interval) * interval + interval + OFFSET_MILLIS;
        return next - nowMillis;
    }

    /** One reading; never throws, because a scheduled task that throws is silently cancelled. */
    void runOnce() {
        try {
            poll();
            if (consecutiveFailures > 0) {
                log.info("Live advances and declines recovered after {} failed readings", consecutiveFailures);
            }
            consecutiveFailures = 0;
        } catch (RuntimeException e) {
            consecutiveFailures++;
            if (consecutiveFailures == 1) {
                log.warn("Could not read the market's advances and declines (will keep trying): {}", e.getMessage());
            } else {
                log.debug("Live advances and declines still failing ({} in a row): {}", consecutiveFailures,
                        e.getMessage());
            }
        }
    }

    /**
     * Reads the market once if the session is on, and stores the reading under its minute.
     *
     * @return the reading, or empty outside the session or when there is nothing to compare against
     */
    public Optional<MarketWatchRepository.LiveBreadth> poll() {
        long now = clock.instant().getEpochSecond();
        LocalDate session = marketClock.sessionDateOf(now);
        if (now < marketClock.sessionOpenEpoch(session) || now > marketClock.sessionCloseEpoch(session)
                || !tradingDay.test(session)) {
            return Optional.empty();
        }
        if (!session.equals(preparedFor)) {
            previousCloses = repository.previousCloses(segment, session);
            // Today has no reading yet: keep one session fewer, and today makes up the number.
            int dropped = repository.pruneLiveBreadth(keepSessions - 1);
            preparedFor = session;
            log.info("Live advances and declines: {} stocks against the previous session's close{}",
                    previousCloses.size(), dropped > 0 ? ", " + dropped + " old readings dropped" : "");
        }
        if (previousCloses.isEmpty()) {
            return Optional.empty();
        }
        Map<String, Double> last = prices.lastPrices(new ArrayList<>(previousCloses.keySet()));
        int above = 0;
        int below = 0;
        int unchanged = 0;
        int[] moved = new int[4];
        List<MarketWatchRepository.LivePrice> priced = new ArrayList<>();
        for (Map.Entry<String, Double> stock : previousCloses.entrySet()) {
            Double price = last.get(stock.getKey());
            if (price == null) {
                continue;
            }
            // Prices are in paise at most; rounding keeps a float's last digit from making a flat stock move.
            long paise = Math.round(price * 100);
            long before = Math.round(stock.getValue() * 100);
            int sign = Long.signum(paise - before);
            if (sign > 0) {
                above++;
            } else if (sign < 0) {
                below++;
            } else {
                unchanged++;
            }
            count(moved, paise, before);
            String[] name = stock.getKey().split("_", 2);
            priced.add(new MarketWatchRepository.LivePrice(name[0], name[1], price, stock.getValue()));
        }
        long minute = now - now % 60;
        repository.saveLivePrices(session, minute, priced);
        repository.saveIndexLiveBreadth(session, minute, now);
        MarketWatchRepository.LiveBreadth reading = new MarketWatchRepository.LiveBreadth(session, minute,
                above, below, unchanged, above + below + unchanged, previousCloses.size(), moved[0], moved[1],
                moved[2], moved[3]);
        repository.saveLiveBreadth(reading, now);
        return Optional.of(reading);
    }

    /**
     * Counts a stock in {@code moved} (up 2%, down 2%, up 5%, down 5% or more) by its price against its previous close,
     * both in paise: a hundred times the move against the close, in whole numbers, so a move of exactly 2% (a stock at
     * its 2% band) counts as one.
     */
    static void count(int[] moved, long paise, long before) {
        if (before <= 0) {
            return;
        }
        long hundredfold = 100 * (paise - before);
        if (hundredfold >= 2 * before) {
            moved[0]++;
        }
        if (hundredfold <= -2 * before) {
            moved[1]++;
        }
        if (hundredfold >= 5 * before) {
            moved[2]++;
        }
        if (hundredfold <= -5 * before) {
            moved[3]++;
        }
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }
}
