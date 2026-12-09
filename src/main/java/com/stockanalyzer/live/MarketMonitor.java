package com.stockanalyzer.live;

import com.stockanalyzer.alert.AlertEngine;
import com.stockanalyzer.alert.SellTargetAlerts;
import com.stockanalyzer.client.CandleDataClient;
import com.stockanalyzer.features.EventDetector;
import com.stockanalyzer.features.FeatureExtractor;
import com.stockanalyzer.features.FeatureVector;
import com.stockanalyzer.features.TimeOfDayVolumeProfile;
import com.stockanalyzer.intraday.GainOpportunityDetector;
import com.stockanalyzer.intraday.TradingCalendar;
import com.stockanalyzer.model.Alert;
import com.stockanalyzer.model.Candle;
import com.stockanalyzer.model.DailyGainSummary;
import com.stockanalyzer.model.GainOpportunity;
import com.stockanalyzer.model.LiveSnapshot;
import com.stockanalyzer.model.LiveSymbolState;
import com.stockanalyzer.model.MarketEvent;
import com.stockanalyzer.model.SignalPrediction;
import com.stockanalyzer.model.StockCandleSeries;
import com.stockanalyzer.model.Side;
import com.stockanalyzer.model.Trade;
import com.stockanalyzer.model.TradingSession;
import com.stockanalyzer.signal.IntradaySignalModel;
import com.stockanalyzer.signal.SignalRequest;
import com.stockanalyzer.store.HeartbeatRepository;
import com.stockanalyzer.store.InstrumentRepository;
import com.stockanalyzer.store.LiveCandleRepository;
import com.stockanalyzer.store.LiveOpportunityRepository;
import com.stockanalyzer.store.MarketEventRepository;
import com.stockanalyzer.store.TradingDayRepository;
import com.stockanalyzer.util.MarketClock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;
import java.util.function.LongSupplier;

/**
 * The market-hours process: polls for new candles every couple of minutes,
 * re-runs the same top-3 detector over the partial day, detects events, scores
 * the model, checks the day's purchases against their sell targets, and redraws
 * the view. The sell-target check is the only thing that alerts.
 *
 * <p>Parts 3 and 4 share this one loop deliberately - the poll tick is exactly
 * the moment at which alert conditions can be evaluated, so there is no second
 * scheduler to keep in step.
 */
public final class MarketMonitor {

    private static final Logger log = LoggerFactory.getLogger(MarketMonitor.class);

    /**
     * How often, while waiting between two ticks, the loop looks in the journal for a new fill. A trade can be
     * imported at any moment, and the wait can be three minutes long, so it cannot be left to the next tick.
     */
    static final int FILL_CHECK_SECONDS = 2;

    private final CandleDataClient candleDataClient;
    private final GainOpportunityDetector detector;
    private final EventDetector eventDetector;
    private final FeatureExtractor featureExtractor;
    private final IntradaySignalModel signalModel;
    private final AlertEngine alertEngine;
    private final SellTargetAlerts sellTargets;
    private final AccountFills accountFills;
    private final HeartbeatRepository heartbeatRepository;
    private final InstrumentRepository instrumentRepository;
    private final LiveCandleRepository liveCandleRepository;
    private final LiveOpportunityRepository liveOpportunityRepository;
    private final MarketEventRepository marketEventRepository;
    private final TradingDayRepository tradingDayRepository;
    private final TradingCalendar calendar;
    private final SessionReconciler reconciler;
    private final LiveView view;
    private final MarketClock clock;
    private final ExecutorService executor;
    private final MonitorSettings settings;
    private final LongSupplier nowSeconds;

    private final Map<String, LiveSessionState> states = new LinkedHashMap<>();
    private final Map<String, EventDetector.PriorSessionContext> priorContexts = new HashMap<>();
    /** Symbols traded today that are not in the tracked list: polled too, so a position can be watched. */
    private final Set<String> untrackedTraded = new LinkedHashSet<>();
    /** Tracked symbols already announced as having a fill today, so the log says so once. */
    private final Set<String> announcedActive = new LinkedHashSet<>();
    /** The latest analysis of each tracked symbol: what the view shows for those not fetched this tick. */
    private final Map<String, LiveSymbolState> latest = new LinkedHashMap<>();
    /** When every symbol was last fetched, in epoch seconds; negative until the first tick. */
    private long lastFullPollEpoch = -1;
    /** How many of today's fills the last tick saw: a different count while the loop waits is a new trade. */
    private int fillsSeen;
    /** How the loop waits; package-private so a test can swap it for one that moves a clock instead of sleeping. */
    IntConsumer sleeper = this::sleep;
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final List<Alert> recentAlerts = new ArrayList<>();

    public MarketMonitor(CandleDataClient candleDataClient,
                         GainOpportunityDetector detector,
                         EventDetector eventDetector,
                         FeatureExtractor featureExtractor,
                         IntradaySignalModel signalModel,
                         AlertEngine alertEngine,
                         SellTargetAlerts sellTargets,
                         AccountFills accountFills,
                         HeartbeatRepository heartbeatRepository,
                         InstrumentRepository instrumentRepository,
                         LiveCandleRepository liveCandleRepository,
                         LiveOpportunityRepository liveOpportunityRepository,
                         MarketEventRepository marketEventRepository,
                         TradingDayRepository tradingDayRepository,
                         TradingCalendar calendar,
                         SessionReconciler reconciler,
                         LiveView view,
                         MarketClock clock,
                         ExecutorService executor,
                         MonitorSettings settings) {
        this(candleDataClient, detector, eventDetector, featureExtractor, signalModel, alertEngine,
                sellTargets, accountFills, heartbeatRepository, instrumentRepository, liveCandleRepository,
                liveOpportunityRepository, marketEventRepository, tradingDayRepository, calendar, reconciler,
                view, clock, executor, settings, () -> System.currentTimeMillis() / 1000);
    }

    /** With an injectable clock, so a test can start the monitor at 10:08 without waiting for it. */
    MarketMonitor(CandleDataClient candleDataClient,
                  GainOpportunityDetector detector,
                  EventDetector eventDetector,
                  FeatureExtractor featureExtractor,
                  IntradaySignalModel signalModel,
                  AlertEngine alertEngine,
                  SellTargetAlerts sellTargets,
                  AccountFills accountFills,
                  HeartbeatRepository heartbeatRepository,
                  InstrumentRepository instrumentRepository,
                  LiveCandleRepository liveCandleRepository,
                  LiveOpportunityRepository liveOpportunityRepository,
                  MarketEventRepository marketEventRepository,
                  TradingDayRepository tradingDayRepository,
                  TradingCalendar calendar,
                  SessionReconciler reconciler,
                  LiveView view,
                  MarketClock clock,
                  ExecutorService executor,
                  MonitorSettings settings,
                  LongSupplier nowSeconds) {
        this.nowSeconds = nowSeconds;
        this.candleDataClient = candleDataClient;
        this.detector = detector;
        this.eventDetector = eventDetector;
        this.featureExtractor = featureExtractor;
        this.signalModel = signalModel;
        this.alertEngine = alertEngine;
        this.sellTargets = sellTargets;
        this.accountFills = accountFills;
        this.heartbeatRepository = heartbeatRepository;
        this.instrumentRepository = instrumentRepository;
        this.liveCandleRepository = liveCandleRepository;
        this.liveOpportunityRepository = liveOpportunityRepository;
        this.marketEventRepository = marketEventRepository;
        this.tradingDayRepository = tradingDayRepository;
        this.calendar = calendar;
        this.reconciler = reconciler;
        this.view = view;
        this.clock = clock;
        this.executor = executor;
        this.settings = settings;
    }

    public void stop() {
        running.set(false);
    }

    /** Runs from now until shortly after the close, then reconciles. */
    public void run(LocalDate sessionDate) {
        if (!calendar.isTradingDay(sessionDate)) {
            log.info("{} is not a trading day; nothing to monitor", sessionDate);
            return;
        }

        prepare(sessionDate);

        loop(sessionDate);

        Map<String, List<GainOpportunity>> liveTop = new LinkedHashMap<>();
        states.forEach((symbol, state) ->
                liveTop.put(symbol, detector.detect(state.completedCandles(nowEpoch()))));
        reconciler.reconcile(sessionDate, followed(), settings.exchange(), settings.segment(),
                settings.intervalMinutes(), liveTop);
        view.close();
    }

    /**
     * Every stock followed today: the ones it started with and any traded since, so a stock first bought today has its
     * session reconciled against the tape at the close like the rest.
     */
    List<String> followed() {
        Set<String> followed = new LinkedHashSet<>(settings.symbols());
        followed.addAll(untrackedTraded);
        return List.copyOf(followed);
    }

    /** Ticks until shortly after the close, or until stopped; package-private so a test can run it on a fake clock. */
    void loop(LocalDate sessionDate) {
        long closeEpoch = clock.sessionCloseEpoch(sessionDate);
        while (running.get() && nowEpoch() <= closeEpoch + settings.postCloseGraceSeconds()) {
            waitForNextTick(sessionDate, tick(sessionDate));
        }
    }

    /**
     * Waits out the pause before the next tick, but gives it up as soon as a new fill is in the journal.
     *
     * <p>With nothing traded the pause is whatever is left of the three minutes between full polls, and a
     * position bought during it would otherwise wait there for the next full poll, on top of the time the
     * fill import itself takes. Looking every {@link #FILL_CHECK_SECONDS} seconds puts it on the fast scan within
     * moments of being imported. Waiting in short slices also lets {@link #stop()} end the wait promptly.
     */
    void waitForNextTick(LocalDate sessionDate, int pauseSeconds) {
        int left = pauseSeconds;
        while (left > 0 && running.get()) {
            int slice = Math.min(left, FILL_CHECK_SECONDS);
            sleeper.accept(slice);
            left -= slice;
            if (left > 0 && newFillSince(sessionDate)) {
                return;
            }
        }
    }

    /** Whether today's journal holds a different number of fills than the last tick saw. A failed read is no news. */
    private boolean newFillSince(LocalDate sessionDate) {
        try {
            return accountFills.on(sessionDate).stream().mapToInt(a -> a.fills().size()).sum() != fillsSeen;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Per-symbol session state and the prior session's context; package-private so a test can set up a tick. */
    void prepare(LocalDate sessionDate) {
        settings.symbols().forEach(symbol ->
                states.put(symbol, new LiveSessionState(symbol, settings.intervalMinutes())));
        loadPriorContexts(sessionDate);
    }

    /**
     * One poll: fetch, analyse, alert, render. Package-private so tests can drive it directly.
     *
     * <p>Two speeds. A symbol with a fill today, bought or sold, is fetched on every tick, and the loop
     * ticks every {@code activePollIntervalSeconds} while there is one, so a position is watched closely
     * and its sell targets are announced within seconds of the price getting there. Every other symbol is
     * fetched once per {@code pollIntervalSeconds}; between those polls the view and the heartbeat carry
     * its last analysis, which is as old as that interval allows. A fill is known once it is in the
     * journal, and the wait between ticks ends as soon as one arrives ({@link #waitForNextTick}), so a new trade is
     * picked up within the live fill import interval and a couple of seconds.
     *
     * @return how many seconds to wait before the next tick
     */
    int tick(LocalDate sessionDate) {
        long now = nowEpoch();
        List<String> degradedSymbols = new ArrayList<>();

        // Any account's fill makes a symbol one to follow closely; sell targets are worked out per account.
        List<AccountFills.Account> accounts = todaysFills(sessionDate);
        List<Trade> fills = accounts.stream().flatMap(account -> account.fills().stream()).toList();
        fillsSeen = fills.size();
        Set<String> traded = new LinkedHashSet<>();
        for (Trade fill : fills) {
            String symbol = fill.symbol();
            traded.add(symbol);
            boolean tracked = settings.symbols().contains(symbol);
            if (!tracked && untrackedTraded.add(symbol)) {
                states.put(symbol, new LiveSessionState(symbol, settings.intervalMinutes()));
                loadPriorContext(symbol, sessionDate);
                log.info("{} was traded today and is not a tracked symbol: polling it every {}s",
                        symbol, settings.activePollIntervalSeconds());
            } else if (tracked && announcedActive.add(symbol)) {
                log.info("{} has a fill today: polling it every {}s instead of every {}s",
                        symbol, settings.activePollIntervalSeconds(), settings.pollIntervalSeconds());
            }
        }

        boolean fullPoll = lastFullPollEpoch < 0 || now - lastFullPollEpoch >= settings.pollIntervalSeconds();
        Set<String> toFetch = new LinkedHashSet<>();
        if (fullPoll) {
            toFetch.addAll(settings.symbols());
            toFetch.addAll(untrackedTraded);
            lastFullPollEpoch = now;
        }
        traded.stream().filter(states::containsKey).forEach(toFetch::add);

        Map<String, List<String>> failuresByCause = new LinkedHashMap<>();
        List<CompletableFuture<Void>> fetches = toFetch.stream()
                .map(symbol -> CompletableFuture.runAsync(() -> {
                    try {
                        fetchInto(symbol, sessionDate, now);
                    } catch (Exception e) {
                        String cause = e.getMessage() == null ? e.toString() : e.getMessage();
                        synchronized (degradedSymbols) {
                            degradedSymbols.add(symbol);
                            failuresByCause.computeIfAbsent(cause, key -> new ArrayList<>()).add(symbol);
                        }
                    }
                }, executor))
                .toList();
        fetches.forEach(CompletableFuture::join);
        logFailures(failuresByCause, toFetch.size());

        // A stock first traded today is analysed and staged like the ones followed from the start: without it its candles
        // are fetched and thrown away, and it is missing from Candles and Calls until the daemon is restarted.
        List<LiveSymbolState> symbolStates = new ArrayList<>();
        for (String symbol : followed()) {
            if (toFetch.contains(symbol)) {
                latest.put(symbol, analyse(symbol, sessionDate, now));
            }
            LiveSymbolState state = latest.get(symbol);
            if (state != null) {
                symbolStates.add(state);
            }
        }

        fireSellTargets(sessionDate, accounts, now);

        long staleness = symbolStates.stream()
                .mapToLong(state -> now - state.lastUpdatedEpoch())
                .max().orElse(0);
        int pause = secondsToNextTick(traded);
        LiveSnapshot snapshot = new LiveSnapshot(sessionDate, now, nowEpoch() + pause,
                Math.max(staleness, 0), !degradedSymbols.isEmpty(),
                degradedSymbols.isEmpty() ? null : degradedSymbols.size() + " symbols not refreshed",
                symbolStates, List.copyOf(recentAlerts));
        heartbeatRepository.beat(sessionDate, symbolStates.size(), !degradedSymbols.isEmpty(),
                degradedSymbols.isEmpty() ? "ok" : "degraded: " + degradedSymbols);
        view.render(snapshot);
        return pause;
    }

    /**
     * The active interval while any symbol being watched has a fill today, otherwise the time left until
     * every symbol is next due; never longer than the latter, and never less than a second.
     */
    private int secondsToNextTick(Set<String> traded) {
        long untilFullPoll = lastFullPollEpoch + settings.pollIntervalSeconds() - nowEpoch();
        boolean watchingATrade = traded.stream().anyMatch(states::containsKey);
        long pause = watchingATrade ? Math.min(settings.activePollIntervalSeconds(), untilFullPoll) : untilFullPoll;
        return (int) Math.max(pause, 1);
    }

    /**
     * One line per distinct cause rather than one per symbol. A blocked token
     * fails every symbol with the identical message, and fifty copies of it per
     * tick buries anything that only went wrong for one stock.
     */
    private void logFailures(Map<String, List<String>> failuresByCause, int attempted) {
        failuresByCause.forEach((cause, symbols) -> {
            if (symbols.size() == 1) {
                log.warn("Poll failed for {}: {}", symbols.getFirst(), cause);
            } else {
                log.warn("Poll failed for {} of {} symbols ({}{}): {}",
                        symbols.size(), attempted,
                        String.join(", ", symbols.subList(0, Math.min(3, symbols.size()))),
                        symbols.size() > 3 ? ", ..." : "", cause);
            }
        });
    }

    private void fetchInto(String symbol, LocalDate sessionDate, long now) {
        LiveSessionState state = states.get(symbol);
        // From the open, not the watermark: the feed reports a running volume total,
        // so a range that starts mid-session cannot tell how much traded before it.
        long from = clock.sessionOpenEpoch(sessionDate);
        LocalDateTime start = LocalDateTime.ofInstant(Instant.ofEpochSecond(from), clock.zone());
        LocalDateTime end = LocalDateTime.ofInstant(Instant.ofEpochSecond(now), clock.zone());
        StockCandleSeries series = candleDataClient.fetchCandles(symbol, settings.exchange(), settings.segment(),
                start, end, settings.intervalMinutes());
        state.merge(series.candles());
    }

    private LiveSymbolState analyse(String symbol, LocalDate sessionDate, long now) {
        LiveSessionState state = states.get(symbol);
        List<Candle> completed = state.completedCandles(now);
        EventDetector.PriorSessionContext context =
                priorContexts.getOrDefault(symbol, EventDetector.PriorSessionContext.none());

        List<GainOpportunity> topSoFar = detector.detect(completed);

        List<MarketEvent> events = List.of();
        List<SignalPrediction> predictions = List.of();
        if (completed.size() >= 2) {
            TradingSession session = new TradingSession(symbol, settings.exchange(), settings.segment(),
                    sessionDate, settings.intervalMinutes(), completed);
            events = eventDetector.detect(session, context);
            persistEvents(symbol, events);

            List<FeatureVector> features = featureExtractor.extract(session, context, events);
            predictions = signalModel.score(new SignalRequest(symbol, sessionDate,
                    settings.horizonMinutes(), features));
        }

        SignalPrediction latest = predictions.stream()
                .max(Comparator.comparingLong(SignalPrediction::tsEpoch))
                .orElse(null);

        Double dayChangePct = null;
        if (context.priorClose() != null && context.priorClose() > 0 && state.lastPrice() > 0) {
            dayChangePct = (state.lastPrice() - context.priorClose()) / context.priorClose() * 100.0;
        }

        stage(symbol, sessionDate, state, now);
        stageOpportunities(symbol, sessionDate, topSoFar);

        return new LiveSymbolState(symbol, state.allCandles(), state.lastCandleProvisional(now), state.lastPrice(),
                dayChangePct, volumeRatio(state.allCandles()), topSoFar, events, latest,
                projectedReturnPct(latest, completed), state.watermark());
    }

    /**
     * Publishes the windows found so far, so the dashboards show a top-3 over
     * the session as it stands rather than over however much of it happened to
     * be ingested. Replaced wholesale each tick, because a later minute can
     * change which windows are best.
     */
    private void stageOpportunities(String symbol, LocalDate sessionDate,
                                    List<GainOpportunity> topSoFar) {
        if (!settings.persistLiveCandles()) {
            return;
        }
        try {
            long instrumentId = instrumentRepository.findOrCreate(symbol, settings.exchange(),
                    settings.segment());
            liveOpportunityRepository.replace(instrumentId, sessionDate, detector.version(), topSoFar);
        } catch (RuntimeException e) {
            log.warn("Could not stage windows for {}: {}", symbol, e.getMessage());
        }
    }

    /**
     * Stores what was detected. Events raise no alerts, but they are the
     * reasons a trade gets attributed to, model features, and the record of what
     * happened that day. Without them every trade would be UNEXPLAINED afterwards.
     *
     * <p>The repository ignores duplicates, so re-detecting the same event on
     * each tick costs nothing.
     */
    private void persistEvents(String symbol, List<MarketEvent> events) {
        if (events.isEmpty()) {
            return;
        }
        try {
            long instrumentId = instrumentRepository.findOrCreate(symbol, settings.exchange(),
                    settings.segment());
            marketEventRepository.saveAll(instrumentId, events, eventDetector.version());
        } catch (RuntimeException e) {
            log.warn("Could not store events for {}: {}", symbol, e.getMessage());
        }
    }

    /**
     * Writes the session so far to staging so the dashboards can follow it live.
     * The newest candle is flagged provisional when its interval has not closed,
     * so nothing downstream mistakes a forming candle for a settled one - and
     * none of this reaches the canonical tables, which only the close-time
     * reconciliation writes.
     */
    private void stage(String symbol, LocalDate sessionDate, LiveSessionState state, long now) {
        if (!settings.persistLiveCandles()) {
            return;
        }
        List<Candle> all = state.allCandles();
        if (all.isEmpty()) {
            return;
        }
        long provisionalFrom = state.lastCandleProvisional(now) ? all.getLast().epochSeconds() : 0;
        try {
            long instrumentId = instrumentRepository.findOrCreate(symbol, settings.exchange(),
                    settings.segment());
            liveCandleRepository.upsertAll(instrumentId, sessionDate, settings.intervalMinutes(),
                    all, provisionalFrom);
        } catch (RuntimeException e) {
            // Staging is a convenience for the dashboards; losing a tick of it
            // must never take the monitor down.
            log.warn("Could not stage live candles for {}: {}", symbol, e.getMessage());
        }
    }

    /**
     * A projection, not an observation: the model's probability applied to the
     * move the recent range makes plausible over the horizon. Rendered as
     * "proj" and stored only as a prediction that gets scored the next day.
     */
    private Double projectedReturnPct(SignalPrediction latest, List<Candle> completed) {
        if (latest == null || completed.size() < 15) {
            return null;
        }
        double price = completed.getLast().close();
        if (price <= 0) {
            return null;
        }
        double averageRange = completed.subList(completed.size() - 14, completed.size()).stream()
                .mapToDouble(candle -> candle.high() - candle.low())
                .average().orElse(0);
        double expectedMovePct = averageRange / price * 100.0
                * Math.sqrt(settings.horizonMinutes() / (double) settings.intervalMinutes());
        return latest.probability() * expectedMovePct;
    }

    private static double volumeRatio(List<Candle> candles) {
        if (candles.size() < 2) {
            return 1.0;
        }
        double mean = candles.stream().mapToLong(Candle::volume).average().orElse(0);
        return mean <= 0 ? 1.0 : candles.getLast().volume() / mean;
    }

    /** Everything filled today in each account, any symbol; empty rather than fatal when the journal cannot be read. */
    private List<AccountFills.Account> todaysFills(LocalDate sessionDate) {
        try {
            return accountFills.on(sessionDate);
        } catch (RuntimeException e) {
            log.warn("Could not read today's fills, so no sell targets this tick: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * For each symbol an account bought today, the sell-target alerts that have come due on that account's position.
     * The first account's alerts do not name it; another account's say whose position it is.
     */
    private void fireSellTargets(LocalDate sessionDate, List<AccountFills.Account> accounts, long now) {
        for (AccountFills.Account account : accounts) {
            Set<String> bought = new LinkedHashSet<>();
            for (Trade fill : account.fills()) {
                if (fill.side() == Side.BUY) {
                    bought.add(fill.symbol());
                }
            }
            for (String symbol : bought) {
                LiveSessionState state = states.get(symbol);
                if (state == null) {
                    continue;
                }
                try {
                    for (Alert alert : sellTargets.due(sessionDate, symbol, account.fills(), state.allCandles(), now,
                            account.primary() ? null : account.name())) {
                        deliver(alert);
                    }
                } catch (RuntimeException e) {
                    // One symbol's trouble, or a sink that cannot post, must never stop the day's monitoring.
                    log.warn("Could not check the sell targets for {}: {}", symbol, e.toString());
                }
            }
        }
    }

    private void deliver(Alert alert) {
        if (alertEngine.fire(alert)) {
            recentAlerts.add(alert);
            while (recentAlerts.size() > 5) {
                recentAlerts.removeFirst();
            }
        }
    }

    private void loadPriorContexts(LocalDate sessionDate) {
        for (String symbol : settings.symbols()) {
            loadPriorContext(symbol, sessionDate);
        }
    }

    /** What the session before this one left a stock: its close, high and low, the baseline for today's events. */
    private void loadPriorContext(String symbol, LocalDate sessionDate) {
        LocalDate previous = calendar.previousTradingDay(sessionDate);
        long instrumentId = instrumentRepository.findOrCreate(symbol, settings.exchange(), settings.segment());
        DailyGainSummary prior = tradingDayRepository
                .find(instrumentId, previous, settings.intervalMinutes())
                .orElse(null);
        TimeOfDayVolumeProfile profile = TimeOfDayVolumeProfile.empty();
        priorContexts.put(symbol, prior == null
                ? new EventDetector.PriorSessionContext(null, null, null, profile)
                : new EventDetector.PriorSessionContext(prior.close(), prior.high(), prior.low(), profile));
    }

    private long nowEpoch() {
        return nowSeconds.getAsLong();
    }

    private void sleep(int seconds) {
        try {
            Thread.sleep(seconds * 1000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            running.set(false);
        }
    }

    /** Everything the loop needs that is configuration rather than collaboration. */
    public record MonitorSettings(List<String> symbols,
                                  String exchange,
                                  String segment,
                                  int intervalMinutes,
                                  int pollIntervalSeconds,
                                  int activePollIntervalSeconds,
                                  int postCloseGraceSeconds,
                                  int horizonMinutes,
                                  boolean persistLiveCandles) {
    }
}
