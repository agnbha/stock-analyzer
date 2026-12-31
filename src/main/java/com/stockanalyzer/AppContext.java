package com.stockanalyzer;

import com.stockanalyzer.alert.AlertEngine;
import com.stockanalyzer.alert.AlertPolicy;
import com.stockanalyzer.alert.AlertSink;
import com.stockanalyzer.alert.CompositeAlertSink;
import com.stockanalyzer.alert.ConsoleAlertSink;
import com.stockanalyzer.alert.FileAlertSink;
import com.stockanalyzer.alert.MacNotificationSink;
import com.stockanalyzer.alert.SellTargetAlerts;
import com.stockanalyzer.auth.GrowwAuthenticator;
import com.stockanalyzer.auth.FileTokenCache;
import com.stockanalyzer.auth.GrowwAuthenticators;
import com.stockanalyzer.canslim.BaseMarker;
import com.stockanalyzer.canslim.CanSlimCriteria;
import com.stockanalyzer.canslim.CanSlimService;
import com.stockanalyzer.canslim.GrowwInstrumentCatalog;
import com.stockanalyzer.canslim.MarketListing;
import com.stockanalyzer.canslim.MarketScan;
import com.stockanalyzer.canslim.CompanyProfileService;
import com.stockanalyzer.canslim.ScreenerCompanyClient;
import com.stockanalyzer.canslim.ScreenerInClient;
import com.stockanalyzer.client.CandleDataClient;
import com.stockanalyzer.client.CandleDataClients;
import com.stockanalyzer.client.RateLimiter;
import com.stockanalyzer.client.TokenBucketRateLimiter;
import com.stockanalyzer.config.AppConfig;
import com.stockanalyzer.features.EventDetector;
import com.stockanalyzer.features.FeatureExtractor;
import com.stockanalyzer.features.RuleEventDetector;
import com.stockanalyzer.intraday.BackfillPlanner;
import com.stockanalyzer.intraday.DailyIngestionService;
import com.stockanalyzer.intraday.DailySummaryBuilder;
import com.stockanalyzer.intraday.DefaultTradingCalendar;
import com.stockanalyzer.intraday.FileHolidaySource;
import com.stockanalyzer.intraday.GainOpportunityDetector;
import com.stockanalyzer.intraday.PriceBasis;
import com.stockanalyzer.intraday.RecomputeService;
import com.stockanalyzer.intraday.SessionSplitter;
import com.stockanalyzer.intraday.TopKNonOverlappingDetector;
import com.stockanalyzer.intraday.TradingCalendar;
import com.stockanalyzer.model.AlertSeverity;
import com.stockanalyzer.model.Product;
import com.stockanalyzer.signal.FallbackSignalModel;
import com.stockanalyzer.signal.HotWindowCalculator;
import com.stockanalyzer.signal.HotWindowSignalModel;
import com.stockanalyzer.signal.IntradaySignalModel;
import com.stockanalyzer.signal.PredictionEvaluator;
import com.stockanalyzer.signal.RestIntradaySignalModel;
import com.stockanalyzer.store.AlertRepository;
import com.stockanalyzer.store.CalendarRepository;
import com.stockanalyzer.store.CandleRepository;
import com.stockanalyzer.store.Database;
import com.stockanalyzer.store.GainOpportunityRepository;
import com.stockanalyzer.store.HeartbeatRepository;
import com.stockanalyzer.store.HeldStockRepository;
import com.stockanalyzer.store.HotWindowRepository;
import com.stockanalyzer.store.IngestionRunRepository;
import com.stockanalyzer.store.InstrumentRepository;
import com.stockanalyzer.store.LiveCandleRepository;
import com.stockanalyzer.store.LiveOpportunityRepository;
import com.stockanalyzer.store.MarketEventRepository;
import com.stockanalyzer.store.PnlPeriodRepository;
import com.stockanalyzer.store.PredictionRepository;
import com.stockanalyzer.store.RealizedLotRepository;
import com.stockanalyzer.store.SchemaMigrator;
import com.stockanalyzer.store.TradeRepository;
import com.stockanalyzer.store.TradingDayRepository;
import com.stockanalyzer.store.CompanyProfileRepository;
import com.stockanalyzer.store.WatchlistPickRepository;
import com.stockanalyzer.store.Week52Repository;
import com.stockanalyzer.store.jdbc.SqliteAlertRepository;
import com.stockanalyzer.client.AccountDataClient;
import com.stockanalyzer.client.GrowwAccountClient;
import com.stockanalyzer.store.jdbc.SqliteAccountBalanceRepository;
import com.stockanalyzer.store.jdbc.SqliteAttributionRepository;
import com.stockanalyzer.store.jdbc.SqliteChartNoteRepository;
import com.stockanalyzer.store.jdbc.SqliteTradeNoteRepository;
import com.stockanalyzer.store.jdbc.SqliteTradeReasonRepository;
import com.stockanalyzer.store.jdbc.SqliteCalendarRepository;
import com.stockanalyzer.store.jdbc.SqliteCanSlimRepository;
import com.stockanalyzer.store.jdbc.SqliteDailyBarRepository;
import com.stockanalyzer.store.jdbc.SqliteFundamentalsCacheRepository;
import com.stockanalyzer.store.jdbc.SqliteCandleRepository;
import com.stockanalyzer.store.jdbc.SqliteGainOpportunityRepository;
import com.stockanalyzer.store.jdbc.SqliteHeartbeatRepository;
import com.stockanalyzer.store.jdbc.SqliteHeldStockRepository;
import com.stockanalyzer.store.jdbc.SqliteHotWindowRepository;
import com.stockanalyzer.store.jdbc.SqliteIngestionRunRepository;
import com.stockanalyzer.store.jdbc.SqliteInstrumentRepository;
import com.stockanalyzer.store.jdbc.SqliteLiveCandleRepository;
import com.stockanalyzer.store.jdbc.SqliteLiveOpportunityRepository;
import com.stockanalyzer.store.jdbc.SqliteMarketEventRepository;
import com.stockanalyzer.store.jdbc.SqliteMarketRejectRepository;
import com.stockanalyzer.store.jdbc.SqlitePnlPeriodRepository;
import com.stockanalyzer.store.jdbc.SqlitePredictionRepository;
import com.stockanalyzer.store.jdbc.SqliteRealizedLotRepository;
import com.stockanalyzer.store.jdbc.SqliteTradeRepository;
import com.stockanalyzer.store.jdbc.SqliteTradingDayRepository;
import com.stockanalyzer.store.jdbc.SqliteCompanyProfileRepository;
import com.stockanalyzer.store.jdbc.SqliteWatchlistPickRepository;
import com.stockanalyzer.store.jdbc.SqliteWeek52Repository;
import com.stockanalyzer.store.AccountBalanceRepository;
import com.stockanalyzer.store.AttributionRepository;
import com.stockanalyzer.store.ChartNoteRepository;
import com.stockanalyzer.store.TradeNoteRepository;
import com.stockanalyzer.store.TradeReasonRepository;
import com.stockanalyzer.trade.BrokerFillSync;
import com.stockanalyzer.trade.CaptureAnalyzer;
import com.stockanalyzer.trade.ChargeModel;
import com.stockanalyzer.trade.ChargeRates;
import com.stockanalyzer.trade.ExecutionDataClient;
import com.stockanalyzer.trade.FifoLotMatcher;
import com.stockanalyzer.trade.GrowwChargeModel;
import com.stockanalyzer.trade.GrowwExecutionClient;
import com.stockanalyzer.trade.PeriodAggregator;
import com.stockanalyzer.trade.PeriodBounds;
import com.stockanalyzer.trade.ReasonAttributor;
import com.stockanalyzer.trade.TradeJournalService;
import com.stockanalyzer.trade.TradeNoteService;
import com.stockanalyzer.watchlist.WatchlistService;
import com.stockanalyzer.config.GrowwProfile;
import com.stockanalyzer.config.GrowwProfiles;
import com.stockanalyzer.store.AccountProfileRepository;
import com.stockanalyzer.store.jdbc.SqliteAccountProfileRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.stockanalyzer.util.MarketClock;

import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.time.LocalDateTime;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/**
 * The composition root shared by every entry point.
 *
 * <p>All concrete-to-interface wiring happens here and nowhere else, so no
 * service class knows it is talking to Groww specifically or to SQLite
 * specifically. The three mains differ only in which of these collaborators
 * they ask for.
 */
public final class AppContext implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(AppContext.class);

    private final AppConfig config;
    private final MarketClock clock;
    private final Database database;
    private final ExecutorService executor;
    private final HttpClient httpClient;
    private final RateLimiter rateLimiter;

    private final InstrumentRepository instrumentRepository;
    private final TradingDayRepository tradingDayRepository;
    private final GainOpportunityRepository gainOpportunityRepository;
    private final CandleRepository candleRepository;
    private final LiveCandleRepository liveCandleRepository;
    private final LiveOpportunityRepository liveOpportunityRepository;
    private final Week52Repository week52Repository;
    private final CalendarRepository calendarRepository;
    private final IngestionRunRepository ingestionRunRepository;
    private final HotWindowRepository hotWindowRepository;
    private final MarketEventRepository marketEventRepository;
    private final PredictionRepository predictionRepository;
    private final AlertRepository alertRepository;
    private final HeartbeatRepository heartbeatRepository;
    private final TradeRepository tradeRepository;
    private final RealizedLotRepository realizedLotRepository;
    private final HeldStockRepository heldStockRepository;
    private final PnlPeriodRepository pnlPeriodRepository;
    private final AttributionRepository attributionRepository;
    private final TradeReasonRepository tradeReasonRepository;
    private final TradeNoteRepository tradeNoteRepository;
    private final ChartNoteRepository chartNoteRepository;
    private final WatchlistPickRepository watchlistPickRepository;
    private final CompanyProfileRepository companyProfileRepository;
    private final AccountBalanceRepository accountBalanceRepository;
    private final Supplier<AccountDataClient> accountDataClient;

    // Built on first use: reading the journal or a stored report must not require
    // API credentials, and constructing the authenticator does.
    private final Supplier<GrowwAuthenticator> authenticator;
    private final Supplier<CandleDataClient> candleDataClient;
    private final GainOpportunityDetector detector;
    private final DailySummaryBuilder summaryBuilder;
    private final TradingCalendar tradingCalendar;
    private final DailyIngestionService ingestionService;
    private final RecomputeService recomputeService;
    private final EventDetector eventDetector;
    private final FeatureExtractor featureExtractor;
    private final IntradaySignalModel signalModel;
    private final TradeJournalService tradeJournalService;
    // One per Groww account, the first first. The repositories above that belong to an account are the first one's.
    private final List<ProfileContext> profiles;
    private final AccountProfileRepository accountProfileRepository;

    public AppContext(AppConfig config) {
        this.config = config;
        this.clock = new MarketClock(ZoneId.of(config.monitorTimezone()),
                LocalTime.parse(config.monitorSessionOpen()), LocalTime.parse(config.monitorSessionClose()));
        this.database = Database.open(config.databaseUrl(), config.databaseBusyTimeoutMillis());
        new SchemaMigrator(database).migrate();
        List<GrowwProfile> configured = GrowwProfiles.load(config);
        String first = configured.getFirst().name();
        this.executor = Executors.newFixedThreadPool(config.fetchConcurrency());
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

        this.instrumentRepository = new SqliteInstrumentRepository(database);
        this.tradingDayRepository = new SqliteTradingDayRepository(database);
        this.gainOpportunityRepository = new SqliteGainOpportunityRepository(database);
        this.candleRepository = new SqliteCandleRepository(database);
        this.liveCandleRepository = new SqliteLiveCandleRepository(database);
        this.liveOpportunityRepository = new SqliteLiveOpportunityRepository(database);
        this.week52Repository = new SqliteWeek52Repository(database);
        this.calendarRepository = new SqliteCalendarRepository(database);
        this.ingestionRunRepository = new SqliteIngestionRunRepository(database);
        this.hotWindowRepository = new SqliteHotWindowRepository(database);
        this.marketEventRepository = new SqliteMarketEventRepository(database);
        this.predictionRepository = new SqlitePredictionRepository(database);
        this.alertRepository = new SqliteAlertRepository(database);
        this.heartbeatRepository = new SqliteHeartbeatRepository(database);
        this.tradeRepository = new SqliteTradeRepository(database, first);
        this.realizedLotRepository = new SqliteRealizedLotRepository(database, first);
        this.heldStockRepository = SqliteHeldStockRepository.of(database, first);
        this.pnlPeriodRepository = new SqlitePnlPeriodRepository(database, first);
        this.attributionRepository = new SqliteAttributionRepository(database);
        this.tradeReasonRepository = new SqliteTradeReasonRepository(database, first);
        this.tradeNoteRepository = new SqliteTradeNoteRepository(database, first);
        this.chartNoteRepository = new SqliteChartNoteRepository(database);
        this.watchlistPickRepository = new SqliteWatchlistPickRepository(database);
        this.companyProfileRepository = new SqliteCompanyProfileRepository(database);
        this.accountBalanceRepository = new SqliteAccountBalanceRepository(database, first);

        this.rateLimiter = new TokenBucketRateLimiter(config.rateLimitPerSecond(),
                config.rateLimitPerMinute(), config.rateLimitPerDay());

        this.authenticator = memoize(() -> GrowwAuthenticators.create(config.growwAuthMode(), httpClient,
                config.growwBaseUrl(), config.growwApiKeyOrNull(), config.growwApiSecretOrNull(),
                config.growwTotpTokenOrNull(), config.growwTotpSecretOrNull(),
                new FileTokenCache(Path.of(config.tokenCachePath())), this.rateLimiter));

        this.candleDataClient = memoize(() -> CandleDataClients.rateLimited(httpClient, authenticator.get(),
                config.growwBaseUrl(), rateLimiter, config.ingestMaxRetries(),
                config.ingestRetryBackoffMillis(), config.backfillMaxDaysPerRequest()));

        this.accountDataClient = memoize(() -> new GrowwAccountClient(httpClient, authenticator.get(),
                config.growwBaseUrl(), config.exchange(), config.segment(), rateLimiter));

        this.detector = new TopKNonOverlappingDetector(config.intradayTopN(),
                PriceBasis.valueOf(config.intradayPriceBasis()),
                TopKNonOverlappingDetector.holdCandles(config.intradayMinHoldMinutes(),
                        config.intradayMinHoldCandles(), config.intradayIntervalMinutes()),
                config.intradayMinGainPct());
        this.summaryBuilder = new DailySummaryBuilder(detector);
        this.tradingCalendar = new DefaultTradingCalendar(
                FileHolidaySource.fromClasspath(config.holidaysFile()), calendarRepository);

        this.ingestionService = new DailyIngestionService(new LazyCandleDataClient(candleDataClient),
                new SessionSplitter(clock),
                summaryBuilder, new BackfillPlanner(tradingCalendar, instrumentRepository, tradingDayRepository),
                instrumentRepository, tradingDayRepository, gainOpportunityRepository, candleRepository,
                calendarRepository, ingestionRunRepository, tradingCalendar, clock, executor,
                config.intradayStoreRawCandles());
        this.recomputeService = new RecomputeService(instrumentRepository, tradingDayRepository,
                gainOpportunityRepository, candleRepository, summaryBuilder, clock);

        this.eventDetector = new RuleEventDetector(clock);
        this.featureExtractor = new FeatureExtractor(clock);

        IntradaySignalModel baseline = new HotWindowSignalModel(hotWindowRepository, clock,
                config.hotWindowBucketMinutes(), config.hotWindowLookbackDays(),
                config.alertHotWindowMinSessions(), config.alertHotWindowMinLowerBound(),
                config.alertHotWindowSkipOpeningMinutes());
        this.signalModel = config.modelEnabled()
                ? new FallbackSignalModel(new RestIntradaySignalModel(httpClient, config.modelServiceUrl(),
                        Duration.ofSeconds(config.modelTimeoutSeconds())), baseline)
                : baseline;

        ChargeRates rates = new ChargeRates(
                config.chargeRate("brokerage.intraday.pct", 0.05),
                config.chargeRate("brokerage.intraday.max", 20.0),
                config.chargeRate("brokerage.delivery.pct", 0.0),
                config.chargeRate("stt.intraday.sell.pct", 0.025),
                config.chargeRate("stt.delivery.pct", 0.1),
                config.chargeRate("exchange.txn.pct", 0.00297),
                config.chargeRate("sebi.pct", 0.0001),
                config.chargeRate("stamp.duty.buy.pct", 0.003),
                config.chargeRate("gst.pct", 18.0));
        ChargeModel chargeModel = new GrowwChargeModel(rates);
        this.tradeJournalService = journal(tradeRepository, realizedLotRepository, pnlPeriodRepository, chargeModel);

        List<ProfileContext> built = new ArrayList<>();
        for (GrowwProfile profile : configured) {
            built.add(profile.primary() ? firstProfile(profile) : otherProfile(profile, chargeModel));
        }
        this.profiles = List.copyOf(built);
        this.accountProfileRepository = new SqliteAccountProfileRepository(database);
        accountProfileRepository.register(configured.stream().map(GrowwProfile::name).toList());
        Map<String, Integer> adopted = accountProfileRepository.adoptUnassigned(first);
        if (!adopted.isEmpty()) {
            log.info("Rows that belonged to no account yet now belong to the first, {}: {}", first, adopted);
        }
    }

    private TradeJournalService journal(TradeRepository trades, RealizedLotRepository lots, PnlPeriodRepository periods,
                                        ChargeModel chargeModel) {
        return new TradeJournalService(trades, lots, periods, instrumentRepository, tradingDayRepository,
                new FifoLotMatcher(), chargeModel, new PeriodAggregator(),
                new PeriodBounds(config.financialYearStartMonth()), config.preferBrokerCharges(), config.exchange(),
                config.segment());
    }

    /** The first account: the login already built for the stock data, and the repositories above. */
    private ProfileContext firstProfile(GrowwProfile profile) {
        return new ProfileContext(profile, authenticator,
                () -> new GrowwExecutionClient(httpClient, authenticator.get(), config.growwBaseUrl(), clock,
                        defaultProduct(), config.segment(), rateLimiter),
                accountDataClient, tradeRepository, realizedLotRepository, accountBalanceRepository,
                tradeReasonRepository, tradeNoteRepository, tradeJournalService,
                reasonAttributorFor(tradeNoteRepository),
                new TradeNoteService(tradeRepository, tradeNoteRepository, clock, sentimentVocabulary()));
    }

    /**
     * A further account: its own login and token cache, and repositories that see only its rows. It shares the rate
     * limiter, so all the accounts together stay within the budget the stock data is planned against.
     */
    private ProfileContext otherProfile(GrowwProfile profile, ChargeModel chargeModel) {
        String name = profile.name();
        Supplier<GrowwAuthenticator> login = memoize(() -> GrowwAuthenticators.create(profile.authMode(), httpClient,
                config.growwBaseUrl(), profile.apiKey(), profile.apiSecret(), profile.totpToken(),
                profile.totpSecret(), new FileTokenCache(Path.of(profile.tokenCachePath())), rateLimiter));
        TradeRepository trades = new SqliteTradeRepository(database, name);
        RealizedLotRepository lots = new SqliteRealizedLotRepository(database, name);
        TradeNoteRepository notes = new SqliteTradeNoteRepository(database, name);
        return new ProfileContext(profile, login,
                () -> new GrowwExecutionClient(httpClient, login.get(), config.growwBaseUrl(), clock,
                        defaultProduct(), config.segment(), rateLimiter),
                memoize(() -> new GrowwAccountClient(httpClient, login.get(), config.growwBaseUrl(), config.exchange(),
                        config.segment(), rateLimiter)),
                trades, lots, new SqliteAccountBalanceRepository(database, name),
                new SqliteTradeReasonRepository(database, name), notes,
                journal(trades, lots, new SqlitePnlPeriodRepository(database, name), chargeModel),
                reasonAttributorFor(notes),
                new TradeNoteService(trades, notes, clock, sentimentVocabulary()));
    }

    private ReasonAttributor reasonAttributorFor(TradeNoteRepository notes) {
        return new ReasonAttributor(marketEventRepository, alertRepository, notes, instrumentRepository,
                config.exchange(), config.segment(), config.reasonLookbackMinutes());
    }

    /** Every Groww account, the first first. */
    public List<ProfileContext> profiles() {
        return profiles;
    }

    /** The first account: the one whose login fetches the stock data. */
    public ProfileContext primaryProfile() {
        return profiles.getFirst();
    }

    /** The account of that name, ignoring case. */
    public java.util.Optional<ProfileContext> profile(String name) {
        return profiles.stream().filter(p -> p.name().equalsIgnoreCase(name.strip())).findFirst();
    }

    public AccountProfileRepository accountProfileRepository() {
        return accountProfileRepository;
    }

    public AlertEngine alertEngine() {
        List<AlertSink> sinks = new ArrayList<>();
        for (String name : config.alertSinks()) {
            switch (name.toLowerCase()) {
                case "console" -> sinks.add(new ConsoleAlertSink(clock));
                case "macos" -> {
                    if (MacNotificationSink.supportedHere()) {
                        sinks.add(new MacNotificationSink(desktopMinSeverity(),
                                config.alertDesktopNotifier(), config.alertDesktopLink()));
                    }
                }
                case "file" -> sinks.add(new FileAlertSink(Path.of(config.alertFilePath())));
                default -> throw new IllegalStateException("Unknown alert sink: " + name);
            }
        }
        return new AlertEngine(new AlertPolicy(alertRepository), new CompositeAlertSink(sinks), alertRepository);
    }

    private AlertSeverity desktopMinSeverity() {
        String configured = config.alertDesktopMinSeverity();
        try {
            return AlertSeverity.valueOf(configured);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("alerts.desktop.min-severity must be one of "
                    + Arrays.toString(AlertSeverity.values()) + ", not '" + configured + "'");
        }
    }

    /** The alert that says when a purchase is worth selling, and at what limit price. */
    public SellTargetAlerts sellTargetAlerts() {
        return new SellTargetAlerts(config.alertSellTargetsPct(), config.alertSellTickSize(),
                config.intradayIntervalMinutes(), config.alertMaxAgeMinutes());
    }

    public HotWindowCalculator hotWindowCalculator() {
        return new HotWindowCalculator(clock, config.hotWindowBucketMinutes());
    }

    public PredictionEvaluator predictionEvaluator() {
        return new PredictionEvaluator(predictionRepository, candleRepository, config.intradayIntervalMinutes());
    }

    /** The first account's; see {@link ProfileContext#reasonAttributor()} for another's. */
    public ReasonAttributor reasonAttributor() {
        return primaryProfile().reasonAttributor();
    }

    /** Records what you thought when you took a trade; see {@code trades note}. */
    public TradeNoteService tradeNoteService() {
        return primaryProfile().tradeNoteService();
    }

    /** The generic sentiments, and the labels that stand for them. */
    public com.stockanalyzer.note.SentimentVocabulary sentimentVocabulary() {
        return new com.stockanalyzer.note.SentimentVocabulary(config.noteSentiments(), config.noteSentimentAliases());
    }

    /** Copies the notes written on the Grafana charts into this database. */
    public com.stockanalyzer.note.ChartNoteSync chartNoteSync() {
        return new com.stockanalyzer.note.ChartNoteSync(
                new com.stockanalyzer.note.GrafanaDbAnnotationSource(java.nio.file.Path.of(config.grafanaDbPath())),
                chartNoteRepository, instrumentRepository, sentimentVocabulary());
    }

    public ChartNoteRepository chartNoteRepository() {
        return chartNoteRepository;
    }

    public TradeReasonRepository tradeReasonRepository() {
        return tradeReasonRepository;
    }

    /**
     * The symbols any account holds now (Groww's latest holdings reading with the fills since), in order: the stocks the
     * market-day daemon follows and Candles and Calls lists.
     */
    public List<String> heldSymbols() {
        return SqliteHeldStockRepository.everyAccount(database).heldNow().stream()
                .map(HeldStockRepository.HeldStock::symbol).distinct().sorted().toList();
    }

    public AccountBalanceRepository accountBalanceRepository() {
        return accountBalanceRepository;
    }

    /** Lazy: authenticating costs a token request, and most commands never ask. */
    public AccountDataClient accountDataClient() {
        return accountDataClient.get();
    }

    public CaptureAnalyzer captureAnalyzer() {
        return new CaptureAnalyzer(gainOpportunityRepository, detector.version());
    }

    public Product defaultProduct() {
        return Product.valueOf(config.tradesDefaultProduct());
    }

    public AppConfig config() {
        return config;
    }

    public MarketClock clock() {
        return clock;
    }

    public RateLimiter rateLimiter() {
        return rateLimiter;
    }

    public HttpClient httpClient() {
        return httpClient;
    }

    public GrowwAuthenticator authenticator() {
        return authenticator.get();
    }

    public CandleDataClient candleDataClient() {
        return candleDataClient.get();
    }

    public GainOpportunityDetector detector() {
        return detector;
    }

    public DailySummaryBuilder summaryBuilder() {
        return summaryBuilder;
    }

    public TradingCalendar tradingCalendar() {
        return tradingCalendar;
    }

    public DailyIngestionService ingestionService() {
        return ingestionService;
    }

    public RecomputeService recomputeService() {
        return recomputeService;
    }

    public EventDetector eventDetector() {
        return eventDetector;
    }

    public FeatureExtractor featureExtractor() {
        return featureExtractor;
    }

    public IntradaySignalModel signalModel() {
        return signalModel;
    }

    /** The broker's order book, sharing this process's token and rate limit. */
    public ExecutionDataClient brokerExecutionClient() {
        return primaryProfile().brokerExecutionClient();
    }

    /** The first account's; each {@link ProfileContext} has its own. */
    public BrokerFillSync brokerFillSync() {
        return primaryProfile().brokerFillSync();
    }

    public TradeJournalService tradeJournalService() {
        return tradeJournalService;
    }

    public Week52Repository week52Repository() {
        return week52Repository;
    }

    public WatchlistService watchlistService() {
        return new WatchlistService(watchlistPickRepository);
    }

    /**
     * Reads the US Treasury yields (from the Treasury), Brent and WTI (the EIA's, via an open dataset), and MCX's crude
     * oil, gold and silver (Groww's candles of their futures; the login happens only when those are read); and the
     * institutions' flows: NSDL's FPI figures (daily, and fortnightly by sector) and NSE's participant-wise open
     * interest file.
     */
    public com.stockanalyzer.markets.MarketSeriesService marketSeriesService() {
        GrowwInstrumentCatalog catalog = instrumentCatalog();
        java.time.Clock utc = java.time.Clock.systemUTC();
        com.stockanalyzer.markets.MarketSources sources = new com.stockanalyzer.markets.MarketSources(
                new com.stockanalyzer.markets.TreasuryYieldClient(httpClient, config.marketsTreasuryBaseUrl()),
                new com.stockanalyzer.markets.OilPricesClient(httpClient, config.marketsOilPricesUrl()),
                new com.stockanalyzer.markets.McxFuturesClient(underlying -> catalog.futures("MCX", underlying),
                        new LazyCandleDataClient(memoize(this::wideRangeCandleDataClient)), utc, clock.zone()),
                new com.stockanalyzer.markets.NsdlFpiClient(httpClient, config.marketsNsdlFpiUrl(), utc, clock.zone(),
                        Duration.ofSeconds(1)),
                new com.stockanalyzer.markets.NseParticipantOiClient(httpClient, config.marketsNseParticipantOiUrl(),
                        utc, clock.zone(), config.marketsParticipantOiHistoryDays(), Duration.ofMillis(400)),
                new com.stockanalyzer.markets.NsdlSectorFpiClient(httpClient, config.marketsNsdlSectorFpiUrl(),
                        Duration.ofSeconds(1), com.stockanalyzer.sector.SectorCatalog.standard()));
        return new com.stockanalyzer.markets.MarketSeriesService(sources, sources::rereadDays,
                new com.stockanalyzer.store.jdbc.SqliteMarketSeriesRepository(database), java.time.Clock.systemUTC());
    }

    /**
     * Reads NSE's announcements feed for the Announcements page, with NSE's lists of listed companies to tell each
     * filing's symbol. Both are files NSE publishes for download, on its archive host. BSE's is read by
     * {@link #bseAnnouncementPoller()}.
     */
    public com.stockanalyzer.announcements.AnnouncementPoller announcementPoller() {
        com.stockanalyzer.announcements.NseAnnouncementFeed feed = new com.stockanalyzer.announcements
                .NseAnnouncementFeed(httpClient, config.nseAnnouncementsFeedUrl(), clock.zone());
        com.stockanalyzer.announcements.NseListedCompaniesClient lists = new com.stockanalyzer.announcements
                .NseListedCompaniesClient(httpClient, config.nseListedMainBoardUrl(), config.nseListedSmeUrl());
        return new com.stockanalyzer.announcements.AnnouncementPoller(feed::read, lists::all, announcementRepository(),
                new com.stockanalyzer.announcements.AnnouncementMarker(), java.time.Clock.systemUTC(),
                Duration.ofHours(config.nseListedMaxAgeHours()));
    }

    /**
     * Reads BSE's announcements feed for the Announcements page, with BSE's equity shares from Groww's instrument list
     * to tell each filing's symbol. Run after {@link #announcementPoller()}, so a BSE copy of an NSE filing read on the
     * same run is paired with it.
     */
    public com.stockanalyzer.announcements.BseAnnouncementPoller bseAnnouncementPoller() {
        com.stockanalyzer.announcements.BseAnnouncementFeed feed = new com.stockanalyzer.announcements
                .BseAnnouncementFeed(httpClient, config.bseAnnouncementsFeedUrl(), clock.zone());
        GrowwInstrumentCatalog catalog = instrumentCatalog();
        return new com.stockanalyzer.announcements.BseAnnouncementPoller(feed::read, () -> {
            try {
                return catalog.bseEquities();
            } catch (java.io.UncheckedIOException | IllegalStateException e) {
                throw new com.stockanalyzer.markets.MarketDataException(
                        "Groww's instrument list not read: " + e.getMessage(), e);
            }
        }, announcementRepository(), new com.stockanalyzer.announcements.AnnouncementMarker(),
                java.time.Clock.systemUTC(), Duration.ofHours(config.nseListedMaxAgeHours()));
    }

    public com.stockanalyzer.store.AnnouncementRepository announcementRepository() {
        return new com.stockanalyzer.store.jdbc.SqliteAnnouncementRepository(database);
    }

    /**
     * Counts the whole market's advances and declines while the session is on, from Groww's last prices, for the
     * market-day daemon. The last-price calls have a limiter of their own: Groww meters live data apart from candles.
     */
    /**
     * The gap check for the Watchlist's stocks at the open, sending through {@code alerts} (the daemon's: the desktop,
     * or the console on a dry run). A symbol is looked up on NSE first, then BSE.
     */
    public com.stockanalyzer.watchlist.WatchlistGapAlerts watchlistGapAlerts(AlertEngine alerts) {
        com.stockanalyzer.watchlist.WatchlistFile file =
                new com.stockanalyzer.watchlist.WatchlistFile(java.nio.file.Path.of(config.watchlistDbPath()));
        SqliteDailyBarRepository bars = new SqliteDailyBarRepository(database);
        return new com.stockanalyzer.watchlist.WatchlistGapAlerts(file::symbols,
                symbol -> instrumentRepository.find(symbol, "NSE", config.segment())
                        .or(() -> instrumentRepository.find(symbol, "BSE", config.segment())),
                instrument -> bars.find(instrument.id()), candleDataClient(), alerts, tradingCalendar(), clock,
                java.time.Clock.systemUTC());
    }

    public com.stockanalyzer.marketwatch.LiveAdvanceDecline liveAdvanceDecline() {
        com.stockanalyzer.client.GrowwLastPriceClient lastPrices = new com.stockanalyzer.client.GrowwLastPriceClient(
                httpClient, authenticator(), config.growwBaseUrl(), config.segment(),
                new TokenBucketRateLimiter(config.liveDataRateLimitPerSecond(), config.liveDataRateLimitPerMinute(), 0));
        TradingCalendar calendar = tradingCalendar();
        return new com.stockanalyzer.marketwatch.LiveAdvanceDecline(lastPrices::lastPrices, calendar::isTradingDay,
                new com.stockanalyzer.store.jdbc.SqliteMarketWatchRepository(database), clock,
                java.time.Clock.systemUTC(), config.segment(), config.marketWatchLiveIntervalSeconds(),
                config.marketWatchLiveKeepSessions());
    }

    /**
     * Keeps the index members and daily bars the Market Watch page counts net new highs from: NSE's lists of members
     * (or the settings' list, for the SENSEX), and the bars through the wide-range client, which logs in to Groww only
     * when a stock's bars are read.
     */
    public com.stockanalyzer.marketwatch.MarketWatchService marketWatchService() {
        com.stockanalyzer.marketwatch.NseIndexListClient nse =
                new com.stockanalyzer.marketwatch.NseIndexListClient(httpClient, config.marketWatchNseListUrl());
        CandleDataClient daily = new LazyCandleDataClient(memoize(this::wideRangeCandleDataClient));
        java.time.Clock utc = java.time.Clock.systemUTC();
        return new com.stockanalyzer.marketwatch.MarketWatchService(nse::members, nse::url,
                (symbol, exchange, from, to) -> com.stockanalyzer.canslim.CompletedBars.of(daily.fetchCandles(symbol,
                        exchange, config.segment(), from.atStartOfDay(), to == null
                                ? java.time.LocalDateTime.now(utc.withZone(clock.zone())) : to.atTime(23, 59),
                        1440).candles(), clock, utc),
                new com.stockanalyzer.store.jdbc.SqliteMarketWatchRepository(database), instrumentRepository,
                new SqliteDailyBarRepository(database), clock, utc, config.exchange(), config.segment(),
                config.marketWatchHistoryDays());
    }

    /**
     * Reads screener.in's AI summary of a company's earnings call on request: the public page for the call, then the
     * summary with the signed-in session (SCREENER_SESSION_ID).
     */
    public com.stockanalyzer.canslim.ConcallSummaryService concallSummaryService() {
        ScreenerCompanyClient client = new ScreenerCompanyClient(httpClient, config.screenerBaseUrl(),
                config.screenerRequestIntervalMillis(), config.screenerRateLimitBackoffMillis());
        String session = config.screenerSessionIdOrNull();
        return new com.stockanalyzer.canslim.ConcallSummaryService(client::fetchProfile,
                path -> client.concallSummary(path, session), companyProfileRepository,
                new com.stockanalyzer.store.jdbc.SqliteConcallSummaryRepository(database), instrumentRepository,
                java.time.Clock.systemUTC(), config.exchange(), config.segment());
    }

    /** Reads company profiles from screener.in's public pages, one at a time at the configured pace. */
    public CompanyProfileService companyProfileService() {
        return new CompanyProfileService(
                new ScreenerCompanyClient(httpClient, config.screenerBaseUrl(),
                        config.screenerRequestIntervalMillis(), config.screenerRateLimitBackoffMillis()),
                companyProfileRepository, instrumentRepository, java.time.Clock.systemUTC(),
                config.exchange(), config.segment(), bseScripCodes());
    }

    /**
     * A BSE-only listing's BSE symbol to its scrip code, from the list of BSE's equities held (read once, when first
     * asked): screener.in files those companies under the code.
     */
    private java.util.function.Function<String, String> bseScripCodes() {
        java.util.Map<String, String> codes = new java.util.HashMap<>();
        boolean[] loaded = {false};
        return symbol -> {
            synchronized (codes) {
                if (!loaded[0]) {
                    announcementRepository().bseEquities().forEach(equity -> codes.putIfAbsent(equity.symbol(),
                            equity.scripCode()));
                    loaded[0] = true;
                }
                return codes.get(symbol);
            }
        };
    }

    /**
     * For daily-interval history, where a year is one request. The ordinary
     * client chunks at five days, which suits one-minute candles and would turn
     * a year of daily bars into seventy-odd needless calls.
     */
    public CandleDataClient wideRangeCandleDataClient() {
        return CandleDataClients.rateLimited(httpClient, authenticator.get(), config.growwBaseUrl(),
                rateLimiter, config.ingestMaxRetries(), config.ingestRetryBackoffMillis(), 400);
    }

    /**
     * The CAN SLIM scan. Built on request: it needs the screener session only
     * when a query is actually run, and daily bars through the wide-range client.
     */
    public CanSlimService canSlimService() {
        CanSlimCriteria criteria = canSlimCriteria();
        CanSlimService.Settings settings = new CanSlimService.Settings(config.exchange(), config.segment(),
                config.canSlimIndexSymbol(), config.canSlimHistoryDays(), config.canSlimMaxCandidates(),
                config.canSlimIncludeUniverse() ? config.stockSymbols() : List.of(),
                config.canSlimFundamentalsCacheDays(), config.canSlimFundamentalsSeasonCheckDays(),
                config.canSlimFundamentalsMaxPagesPerRun());
        return new CanSlimService(
                new ScreenerInClient(httpClient, config.screenerBaseUrl(), config.screenerSessionIdOrNull()),
                new ScreenerCompanyClient(httpClient, config.screenerBaseUrl(),
                        config.screenerRequestIntervalMillis(), config.screenerRateLimitBackoffMillis()),
                new SqliteFundamentalsCacheRepository(database), new SqliteMarketRejectRepository(database),
                wideRangeCandleDataClient(), instrumentRepository, new SqliteDailyBarRepository(database),
                new SqliteCanSlimRepository(database), heldStockRepository, clock, java.time.Clock.systemUTC(),
                executor, criteria, settings);
    }

    /** The boxes on CAN SLIM's chart, from the bars held: no broker, no screener, so no credentials either. */
    public BaseMarker baseMarker() {
        return new BaseMarker(new SqliteDailyBarRepository(database), new SqliteCanSlimRepository(database),
                canSlimCriteria());
    }

    /** The CAN SLIM thresholds: the defaults, as the {@code canslim.*} settings change them. */
    private CanSlimCriteria canSlimCriteria() {
        CanSlimCriteria d = CanSlimCriteria.defaults();
        return new CanSlimCriteria(
                config.canSlim("min.qtr.profit.growth.pct", d.minQtrProfitGrowthPct()),
                config.canSlim("min.qtr.sales.growth.pct", d.minQtrSalesGrowthPct()),
                config.canSlim("min.profit.growth.3y.pct", d.minProfitGrowth3yPct()),
                config.canSlim("min.roe.pct", d.minRoePct()),
                config.canSlim("max.pct.from.high", d.maxPctFromHigh()),
                config.canSlim("min.up.down.volume.ratio", d.minUpDownVolumeRatio()),
                (int) config.canSlim("min.rs.rating", d.minRsRating()),
                (int) config.canSlim("min.base.sessions", d.minBaseSessions()),
                (int) config.canSlim("max.base.sessions", d.maxBaseSessions()),
                config.canSlim("max.base.depth.pct", d.maxBaseDepthPct()),
                config.canSlim("min.prior.advance.pct", d.minPriorAdvancePct()),
                config.canSlim("breakout.volume.ratio", d.breakoutVolumeRatio()),
                config.canSlim("buy.range.pct", d.buyRangePct()),
                (int) config.canSlim("buy.window.sessions", d.buyWindowSessions()),
                config.canSlim("watch.within.pct", d.watchWithinPct()),
                (int) config.canSlim("breakout.lookback.sessions", d.breakoutLookbackSessions()),
                config.canSlim("stop.loss.pct", d.stopLossPct()),
                config.canSlim("heavy.volume.ratio", d.heavyVolumeRatio()),
                config.canSlim("climax.run.pct", d.climaxRunPct()),
                config.canSlim("climax.min.gain.pct", d.climaxMinGainPct()),
                config.canSlim("rally.min.pct", d.rallyMinPct()),
                config.canSlim("distribution.drop.pct", d.distributionDropPct()),
                (int) config.canSlim("distribution.under.pressure", d.distributionUnderPressure()),
                (int) config.canSlim("distribution.correction", d.distributionCorrection()),
                config.canSlim("flat.base.max.depth.pct", d.flatBaseMaxDepthPct()),
                (int) config.canSlim("double.bottom.min.sessions", d.doubleBottomMinSessions()),
                (int) config.canSlim("double.bottom.min.leg.sessions", d.doubleBottomMinLegSessions()),
                config.canSlim("double.bottom.max.low.gap.pct", d.doubleBottomMaxLowGapPct()),
                config.canSlim("double.bottom.min.recovery.pct", d.doubleBottomMinRecoveryPct()),
                (int) config.canSlim("double.bottom.min.right.sessions", d.doubleBottomMinRightSessions()),
                (int) config.canSlim("cup.min.sessions", d.cupMinSessions()),
                (int) config.canSlim("handle.min.sessions", d.handleMinSessions()),
                (int) config.canSlim("handle.max.sessions", d.handleMaxSessions()),
                config.canSlim("handle.max.depth.pct", d.handleMaxDepthPct()),
                config.canSlim("handle.max.below.high.pct", d.handleMaxBelowHighPct()),
                config.canSlim("handle.dry.up.volume.ratio", d.handleDryUpVolumeRatio()));
    }

    /**
     * The whole-market part of a CAN SLIM scan: every listed equity the instrument list carries, under
     * the {@code canslim.market.*} settings.
     *
     * @param limit when positive, only about this many listings, spread evenly through the list - for
     *              trying the scan without spending thousands of requests
     */
    public MarketScan canSlimMarket(int limit) {
        List<MarketListing> listings = instrumentCatalog().listings();
        if (limit > 0 && limit < listings.size()) {
            List<MarketListing> sample = new ArrayList<>(limit);
            for (int i = 0; i < limit; i++) {
                sample.add(listings.get((int) ((long) i * listings.size() / limit)));
            }
            listings = sample;
        }
        return new MarketScan(listings, config.canSlimMarketMinSessions(), config.canSlimMarketMinPrice(),
                config.canSlimMarketMinTurnover(), config.canSlimMarketMaxStaleDays(),
                config.canSlimMarketFundamentalsMinRs(), config.canSlimMarketKeepRuns(),
                config.canSlimMarketMinMarketCapCr(), config.canSlimMarketRejectDays(), canSlimListingsInFull());
    }

    /**
     * The Wedge Pop scan: every stock with daily bars, left out by the CAN SLIM market scan's own tests for a stock
     * that barely trades. Reads only the database.
     */
    public com.stockanalyzer.stage2.Stage2Service stage2Service() {
        return new com.stockanalyzer.stage2.Stage2Service(
                new com.stockanalyzer.store.jdbc.SqliteStage2Repository(database),
                new com.stockanalyzer.store.jdbc.SqliteWedgePopRepository(database), new SqliteDailyBarRepository(database),
                clock, java.time.Clock.systemUTC(),
                new com.stockanalyzer.stage2.Stage2Service.Settings(config.segment(),
                        config.canSlimMarketMinSessions(), config.canSlimMarketMinPrice(),
                        config.canSlimMarketMinTurnover(), config.canSlimMarketMaxStaleDays(),
                        (int) config.stage2("top", 200), config.stage2("touch.pct", 1),
                        config.stage2("near.pct", 3), (int) config.stage2("keep.runs", 250)));
    }

    /** Why each fill was taken, against the scans' setups, the EMAs and the stops before it (Account Overview). */
    public com.stockanalyzer.review.TradeReviewService tradeReviewService() {
        return new com.stockanalyzer.review.TradeReviewService(
                new com.stockanalyzer.store.jdbc.SqliteTradeReviewRepository(database),
                new SqliteDailyBarRepository(database),
                new com.stockanalyzer.review.TradeReviewer(new com.stockanalyzer.review.TradeReviewer.Settings(
                        config.canSlim("buy.range.pct", 5), config.wedgePop("buy.range.pct", 5),
                        config.review("near.pivot.pct", 5), config.review("touch.pct", 1),
                        config.review("near.ema.pct", 3))),
                java.time.Clock.systemUTC());
    }

    public com.stockanalyzer.wedgepop.WedgePopService wedgePopService() {
        com.stockanalyzer.wedgepop.WedgePopCriteria d = com.stockanalyzer.wedgepop.WedgePopCriteria.defaults();
        com.stockanalyzer.wedgepop.WedgePopCriteria criteria = new com.stockanalyzer.wedgepop.WedgePopCriteria(
                (int) config.wedgePop("low.window", d.lowWindow()),
                (int) config.wedgePop("min.retreat", d.minRetreat()),
                (int) config.wedgePop("prior.window", d.priorWindow()),
                config.wedgePop("min.decline.pct", d.minDeclinePct()),
                config.wedgePop("max.ema.spread.pct", d.maxEmaSpreadPct()),
                config.wedgePop("spread.shrink", d.spreadShrink()),
                config.wedgePop("pivot.over.ema.pct", d.pivotOverEmaPct()),
                config.wedgePop("max.depth.pct", d.maxDepthPct()),
                config.wedgePop("dry.up.volume.ratio", d.dryUpVolumeRatio()),
                config.wedgePop("pop.volume.ratio", d.popVolumeRatio()),
                config.wedgePop("pop.close.position", d.popClosePosition()),
                (int) config.wedgePop("recent.pop.sessions", d.recentPopSessions()),
                (int) config.wedgePop("recent.sell.sessions", d.recentSellSessions()),
                config.wedgePop("near.pivot.pct", d.nearPivotPct()),
                config.wedgePop("buy.range.pct", d.buyRangePct()));
        return new com.stockanalyzer.wedgepop.WedgePopService(
                new com.stockanalyzer.store.jdbc.SqliteWedgePopRepository(database), new SqliteDailyBarRepository(database),
                criteria, clock, java.time.Clock.systemUTC(),
                new com.stockanalyzer.wedgepop.WedgePopService.Settings(config.segment(),
                        config.canSlimMarketMinSessions(), config.canSlimMarketMinPrice(),
                        config.canSlimMarketMinTurnover(), config.canSlimMarketMaxStaleDays(),
                        (int) config.wedgePop("keep.runs", 30)));
    }

    /**
     * The stops for every account's held shares in the next session, from the daily bars the CAN SLIM scan stores.
     * Reads only the database.
     */
    public com.stockanalyzer.stoploss.StopLossService stopLossService() {
        com.stockanalyzer.stoploss.StopLossCriteria d = com.stockanalyzer.stoploss.StopLossCriteria.defaults();
        com.stockanalyzer.stoploss.StopLossCriteria criteria = new com.stockanalyzer.stoploss.StopLossCriteria(
                (int) config.stopLoss("swing.sessions", d.swingSessions()),
                (int) config.stopLoss("key.candle.sessions", d.keyCandleSessions()),
                config.stopLoss("key.candle.volume.ratio", d.keyCandleVolumeRatio()),
                (int) config.stopLoss("trend.sessions", d.trendSessions()),
                (int) config.stopLoss("pivot.strength", d.pivotStrength()),
                (int) config.stopLoss("atr.sessions", d.atrSessions()),
                config.stopLoss("buffer.atr", d.bufferAtr()),
                config.stopLoss("min.gap.atr", d.minGapAtr()),
                config.stopLoss("max.risk.pct", d.maxRiskPct()),
                config.stopLoss("lock.from.pct", d.lockFromPct()),
                config.stopLoss("lock.share.pct", d.lockSharePct()),
                config.alertSellTickSize());
        return new com.stockanalyzer.stoploss.StopLossService(SqliteHeldStockRepository.everyAccount(database),
                instrumentRepository, new SqliteDailyBarRepository(database), tradingCalendar, criteria,
                config.segment());
    }

    /** The stops kept for the Watchlist page and the GTTs read from Groww beside them. */
    public com.stockanalyzer.store.StopLossRepository stopLossRepository() {
        return new com.stockanalyzer.store.jdbc.SqliteStopLossRepository(database);
    }

    /** The trigger and limit price to set in a GTT for a stop, under the {@code stoploss.gtt.*} settings. */
    public com.stockanalyzer.stoploss.GttPrices gttPrices() {
        return new com.stockanalyzer.stoploss.GttPrices(config.stopLoss("gtt.round.pct", 0.5),
                config.stopLoss("gtt.limit.pct", 0.5));
    }

    /** Reads the account's GTTs from Groww, logging it in when first used. Reads only. */
    public com.stockanalyzer.client.GttReader gttReader(ProfileContext profile) {
        return new com.stockanalyzer.client.GrowwGttReader(httpClient, profile.authenticator(), config.growwBaseUrl(),
                rateLimiter, () -> java.time.LocalDateTime.now(clock.zone()));
    }

    /** The listings of the sectors asked to be listed in full, as the company pages read so far name them. */
    private java.util.Set<String> canSlimListingsInFull() {
        SqliteCompanyProfileRepository profiles = new SqliteCompanyProfileRepository(database);
        java.util.Set<String> listings = new java.util.LinkedHashSet<>();
        for (String sector : config.canSlimMarketFullSectors()) {
            java.util.Set<String> found = profiles.listingsInSector(sector, config.segment(),
                    config.canSlimMarketMinMarketCapCr());
            if (found.isEmpty()) {
                log.warn("canslim.market.full.sectors names '{}', and no company page puts anything above the "
                        + "market-cap floor in it: is it spelled as table sector spells it?", sector);
            }
            listings.addAll(found);
        }
        return listings;
    }

    /** Groww's list of every instrument, kept on disk under the {@code canslim.catalog.*} settings. */
    private GrowwInstrumentCatalog instrumentCatalog() {
        return new GrowwInstrumentCatalog(httpClient, new GrowwInstrumentCatalog.Settings(
                config.canSlimCatalogUrl(), java.nio.file.Path.of(config.canSlimCatalogCache()),
                Duration.ofHours(config.canSlimCatalogMaxAgeHours()), config.canSlimMarketExchanges(),
                config.canSlimMarketNseSeries(), config.canSlimMarketBseSeries(),
                config.canSlimMarketExcluded()));
    }

    public LiveOpportunityRepository liveOpportunityRepository() {
        return liveOpportunityRepository;
    }

    public LiveCandleRepository liveCandleRepository() {
        return liveCandleRepository;
    }

    public InstrumentRepository instrumentRepository() {
        return instrumentRepository;
    }

    public TradingDayRepository tradingDayRepository() {
        return tradingDayRepository;
    }

    public GainOpportunityRepository gainOpportunityRepository() {
        return gainOpportunityRepository;
    }

    public HotWindowRepository hotWindowRepository() {
        return hotWindowRepository;
    }

    public MarketEventRepository marketEventRepository() {
        return marketEventRepository;
    }

    public AlertRepository alertRepository() {
        return alertRepository;
    }

    public HeartbeatRepository heartbeatRepository() {
        return heartbeatRepository;
    }

    public TradeRepository tradeRepository() {
        return tradeRepository;
    }

    public RealizedLotRepository realizedLotRepository() {
        return realizedLotRepository;
    }

    public AttributionRepository attributionRepository() {
        return attributionRepository;
    }

    public ExecutorService executor() {
        return executor;
    }

    /** Defers the first credential check to the first actual fetch. */
    private record LazyCandleDataClient(Supplier<CandleDataClient> delegate) implements CandleDataClient {

        @Override
        public com.stockanalyzer.model.StockCandleSeries fetchCandles(
                String symbol, String exchange, String segment,
                LocalDateTime startTime, LocalDateTime endTime, int intervalMinutes) {
            return delegate.get().fetchCandles(symbol, exchange, segment, startTime, endTime, intervalMinutes);
        }
    }

    private static <T> Supplier<T> memoize(Supplier<T> factory) {
        return new Supplier<>() {
            private volatile T value;

            @Override
            public T get() {
                T local = value;
                if (local == null) {
                    synchronized (this) {
                        local = value;
                        if (local == null) {
                            value = local = factory.get();
                        }
                    }
                }
                return local;
            }
        };
    }

    @Override
    public void close() {
        executor.shutdown();
        database.close();
    }
}
