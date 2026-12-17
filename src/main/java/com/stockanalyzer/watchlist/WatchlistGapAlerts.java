package com.stockanalyzer.watchlist;

import com.stockanalyzer.alert.AlertEngine;
import com.stockanalyzer.canslim.DailyBar;
import com.stockanalyzer.client.CandleDataClient;
import com.stockanalyzer.intraday.TradingCalendar;
import com.stockanalyzer.model.Alert;
import com.stockanalyzer.model.AlertSeverity;
import com.stockanalyzer.model.Candle;
import com.stockanalyzer.model.Instrument;
import com.stockanalyzer.util.MarketClock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * A desktop alert when a stock on the Watchlist opens with a gap: its first trade of the session above the previous
 * session's high (a gap up) or below its low (a gap down). An open inside the previous day's range is no gap, however
 * far from the close.
 *
 * <p>From a minute after the open, once a minute until the close, the Watchlist is read again (a stock ticked during
 * the session is checked too) and every stock not yet settled today is looked at: its opening price is the open of
 * its first one-minute candle of the session (see {@link #openingPrice}), and the previous session's bar comes from the daily bars, or from the
 * provider when the evening batch has not stored it. A stock is settled once its open is known, gap or not; one with
 * no candle yet (not traded) is tried again each minute, {@link #MAX_TRIES} times. Each alert is keyed by the stock and
 * the session, so a daemon restarted mid-session does not send it again. The opening price is the one the pre-open
 * auction set, the daily candle's open.
 */
public final class WatchlistGapAlerts implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(WatchlistGapAlerts.class);

    static final String RULE = "watchlist-gap";
    /** How often a stock with no opening candle yet is tried before it is left for the day. */
    static final int MAX_TRIES = 15;
    /** After the open: the first minute's candle is complete, and the provider has had a few seconds to serve it. */
    static final long FIRST_CHECK_AFTER_OPEN_SECONDS = 65;
    private static final long INTERVAL_SECONDS = 60;
    private static final int DAILY_INTERVAL = 1440;
    /** The pre-open session, 09:00 to the open: the start of the request for the opening candle. */
    static final int PRE_OPEN_MINUTES = 15;

    /** The stock's previous session: its high, low and close. */
    record PreviousBar(LocalDate date, double high, double low, double close) {
    }

    private final Supplier<List<String>> watched;
    private final Function<String, Optional<Instrument>> instruments;
    private final Function<Instrument, List<DailyBar>> dailyBars;
    private final CandleDataClient candles;
    private final AlertEngine alerts;
    private final TradingCalendar calendar;
    private final MarketClock marketClock;
    private final Clock clock;
    private final ScheduledExecutorService scheduler;

    private LocalDate session;
    private final Set<String> settled = new HashSet<>();
    private final Map<String, Integer> tries = new HashMap<>();

    /**
     * @param watched     the symbols on the Watchlist now
     * @param instruments a symbol's instrument (its exchange), empty when it is not known
     * @param dailyBars   the stored daily bars of an instrument, oldest first
     * @param candles     the provider's candles: one-minute for the open, daily for a missing previous bar
     */
    public WatchlistGapAlerts(Supplier<List<String>> watched, Function<String, Optional<Instrument>> instruments,
                              Function<Instrument, List<DailyBar>> dailyBars, CandleDataClient candles,
                              AlertEngine alerts, TradingCalendar calendar, MarketClock marketClock, Clock clock) {
        this.watched = watched;
        this.instruments = instruments;
        this.dailyBars = dailyBars;
        this.candles = candles;
        this.alerts = alerts;
        this.calendar = calendar;
        this.marketClock = marketClock;
        this.clock = clock;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "watchlist-gaps");
            thread.setDaemon(true);
            return thread;
        });
    }

    /** Checks once a minute from a minute after the open (or now, when that is later) to the close. */
    public void start() {
        long now = clock.instant().getEpochSecond();
        LocalDate today = marketClock.sessionDateOf(now);
        long first = marketClock.sessionOpenEpoch(today) + FIRST_CHECK_AFTER_OPEN_SECONDS;
        try {
            scheduler.scheduleAtFixedRate(this::runOnce, Math.max(0, first - now), INTERVAL_SECONDS, TimeUnit.SECONDS);
            log.info("Watching the Watchlist for gaps at the open");
        } catch (RejectedExecutionException e) {
            // Closed already: the daemon is stopping.
        }
    }

    /** One check; never throws, because a scheduled task that throws is silently cancelled. */
    void runOnce() {
        try {
            check();
        } catch (RuntimeException e) {
            log.warn("Could not check the Watchlist for gaps (will try again): {}", e.getMessage());
        }
    }

    /**
     * Looks at every stock on the Watchlist not settled today, while the session is on.
     *
     * @return the alerts sent
     */
    List<Alert> check() {
        long now = clock.instant().getEpochSecond();
        LocalDate today = marketClock.sessionDateOf(now);
        if (now < marketClock.sessionOpenEpoch(today) + FIRST_CHECK_AFTER_OPEN_SECONDS
                || now > marketClock.sessionCloseEpoch(today) || !calendar.isTradingDay(today)) {
            return List.of();
        }
        if (!today.equals(session)) {
            session = today;
            settled.clear();
            tries.clear();
        }
        List<Alert> sent = new java.util.ArrayList<>();
        for (String symbol : watched.get()) {
            if (settled.contains(symbol) || tries.getOrDefault(symbol, 0) >= MAX_TRIES) {
                continue;
            }
            try {
                checkStock(symbol, today, now).ifPresent(alert -> {
                    if (alerts.fire(alert)) {
                        sent.add(alert);
                    }
                });
            } catch (RuntimeException e) {
                int tried = tries.merge(symbol, 1, Integer::sum);
                log.debug("Gap check for {} failed ({} of {}): {}", symbol, tried, MAX_TRIES, e.getMessage());
            }
        }
        return sent;
    }

    /** The alert for one stock, empty when it opened inside yesterday's range or its open is not known yet. */
    private Optional<Alert> checkStock(String symbol, LocalDate today, long now) {
        Optional<Instrument> found = instruments.apply(symbol);
        if (found.isEmpty()) {
            settled.add(symbol);
            log.info("Gap check: {} is on the Watchlist but not a known stock", symbol);
            return Optional.empty();
        }
        Instrument instrument = found.get();
        Optional<Double> open = openingPrice(instrument, today, now);
        if (open.isEmpty()) {
            tries.merge(symbol, 1, Integer::sum);
            return Optional.empty();
        }
        Optional<PreviousBar> previous = previousBar(instrument, today);
        if (previous.isEmpty()) {
            tries.merge(symbol, 1, Integer::sum);
            return Optional.empty();
        }
        settled.add(symbol);
        return gap(symbol, today, open.get(), previous.get(), now);
    }

    /**
     * The alert for an open above the previous high or below the previous low; empty for an open inside the range.
     * Compared in paise, so a float's last digit cannot make an open at the high a gap.
     */
    static Optional<Alert> gap(String symbol, LocalDate session, double open, PreviousBar previous, long firedAt) {
        long openPaise = Math.round(open * 100);
        boolean up = openPaise > Math.round(previous.high() * 100);
        boolean down = openPaise < Math.round(previous.low() * 100);
        if (!up && !down) {
            return Optional.empty();
        }
        double fromClose = (open / previous.close() - 1) * 100;
        double beyond = up ? (open / previous.high() - 1) * 100 : (open / previous.low() - 1) * 100;
        String title = symbol + (up ? " gapped up" : " gapped down");
        String message = String.format(Locale.ROOT,
                "Opened at %.2f, %+.2f%% on the previous close %.2f and %+.2f%% beyond the previous %s %.2f (%s).",
                open, fromClose, previous.close(), beyond, up ? "high" : "low", up ? previous.high() : previous.low(),
                previous.date());
        return Optional.of(new Alert(session, firedAt, symbol, RULE, AlertSeverity.NOTABLE, title, message,
                String.join(":", RULE, symbol, session.toString())));
    }

    /**
     * The open of the session's first one-minute candle; empty when the stock has not traded yet. Asked for from
     * {@link #PRE_OPEN_MINUTES} before the open: Groww then gives that candle the opening price the pre-open auction
     * set (as the daily candle has it), where a request from the open itself gives the first trade after it.
     */
    private Optional<Double> openingPrice(Instrument instrument, LocalDate today, long now) {
        LocalDateTime from = today.atTime(marketClock.sessionOpen()).minusMinutes(PRE_OPEN_MINUTES);
        LocalDateTime to = LocalDateTime.ofInstant(java.time.Instant.ofEpochSecond(now), marketClock.zone());
        long openEpoch = marketClock.sessionOpenEpoch(today);
        return candles.fetchCandles(instrument.symbol(), instrument.exchange(), instrument.segment(), from, to, 1)
                .candles().stream()
                .filter(candle -> candle.epochSeconds() >= openEpoch && candle.epochSeconds() <= now)
                .min(Comparator.comparingLong(Candle::epochSeconds))
                .map(Candle::open);
    }

    /** The previous trading session's bar: stored, or else the provider's daily candle for that day. */
    private Optional<PreviousBar> previousBar(Instrument instrument, LocalDate today) {
        LocalDate previous = calendar.previousTradingDay(today);
        Optional<PreviousBar> stored = dailyBars.apply(instrument).stream()
                .filter(bar -> bar.date().equals(previous))
                .findFirst()
                .map(bar -> new PreviousBar(bar.date(), bar.high(), bar.low(), bar.close()));
        if (stored.isPresent()) {
            return stored;
        }
        return candles.fetchCandles(instrument.symbol(), instrument.exchange(), instrument.segment(),
                        previous.atStartOfDay(), today.atStartOfDay(), DAILY_INTERVAL)
                .candles().stream()
                .filter(candle -> marketClock.sessionDateOf(candle.epochSeconds()).equals(previous))
                .findFirst()
                .map(candle -> new PreviousBar(previous, candle.high(), candle.low(), candle.close()));
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }
}
