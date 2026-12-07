package com.stockanalyzer;

import com.stockanalyzer.client.CandleDataClient;
import com.stockanalyzer.config.AppConfig;
import com.stockanalyzer.model.Candle;
import com.stockanalyzer.intraday.IngestionReport;
import com.stockanalyzer.model.HotWindow;
import com.stockanalyzer.report.DailyOpportunityReporter;
import com.stockanalyzer.report.HistoryReporter;
import com.stockanalyzer.report.OpportunityCsvExporter;
import com.stockanalyzer.store.OpportunityRow;
import com.stockanalyzer.store.WatchlistPickRepository;
import com.stockanalyzer.util.Args;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;

/**
 * Part 1 entry point: fetch and analyse sessions, read the accumulated history
 * back, and maintain the time-of-day prior that Part 3 alerts fire from.
 *
 * <pre>
 *   daily [--date YYYY-MM-DD]        yesterday's session, or a specific one
 *   backfill --from D --to D         seed the previous months
 *   ... --force                      re-fetch days already stored, for a session
 *                                    that was ingested while the market was open
 *   recompute --from D [--to D]      re-run the detector on stored candles, no API calls
 *   report [--symbol S] [--months N] read the accumulated history back
 *   export --from D --to D --out F   write the opportunities to CSV
 *   hot-windows [--lookback N]       recompute the time-of-day prior
 *   evaluate [--date D]              score yesterday's predictions against what happened
 *   consolidate [--date D]           re-fetch the session authoritatively and clear its staging
 *   week52 [--days 365]              refresh the 52-week high/low from daily candles
 *   watchlist [--date D] [--top N]   write down the evening's shortlist for the Watchlist's scorecard
 *   watchlist-replay --from D [--to D] [--top N]
 *                                    rebuild shortlists from stored sessions (evenings logged live are kept)
 * </pre>
 */
public final class DailyAnalysisMain {

    public static void main(String[] args) {
        Args parsed = Args.parse(args);
        String command = parsed.command("daily");

        try (AppContext context = new AppContext(AppConfig.load())) {
            switch (command) {
                case "daily" -> daily(context, parsed);
                case "backfill" -> backfill(context, parsed);
                case "recompute" -> recompute(context, parsed);
                case "report" -> report(context, parsed);
                case "export" -> export(context, parsed);
                case "hot-windows" -> hotWindows(context, parsed);
                case "evaluate" -> evaluate(context, parsed);
                case "consolidate" -> consolidate(context, parsed);
                case "week52" -> week52(context, parsed);
                case "watchlist" -> watchlist(context, parsed);
                case "watchlist-replay" -> watchlistReplay(context, parsed);
                default -> {
                    System.err.println("Unknown command: " + command);
                    System.err.println("Try: daily | backfill | recompute | report | export "
                            + "| hot-windows | evaluate | consolidate | week52 | watchlist | watchlist-replay");
                    System.exit(2);
                }
            }
        }
    }

    private static void daily(AppContext context, Args args) {
        LocalDate sessionDate = args.date("date",
                context.tradingCalendar().previousTradingDay(LocalDate.now(context.clock().zone()).plusDays(1)));
        AppConfig config = context.config();

        IngestionReport report = context.ingestionService().ingest(config.stockSymbols(), config.exchange(),
                config.segment(), sessionDate, sessionDate, config.intradayIntervalMinutes(), "daily",
                args.flag("force"));

        List<OpportunityRow> opportunities = context.gainOpportunityRepository()
                .findRange(sessionDate, sessionDate, context.detector().version(), null);
        new DailyOpportunityReporter(context.clock()).report(sessionDate, report, opportunities);
        exitNonZeroOnTotalFailure(report);
    }

    private static void backfill(AppContext context, Args args) {
        LocalDate from = LocalDate.parse(args.require("from"));
        LocalDate to = args.date("to", LocalDate.now(context.clock().zone()).minusDays(1));
        AppConfig config = context.config();

        System.out.printf("Backfilling %s to %s for %d symbols%n", from, to, config.stockSymbols().size());
        IngestionReport report = context.ingestionService().ingest(config.stockSymbols(), config.exchange(),
                config.segment(), from, to, config.intradayIntervalMinutes(), "backfill",
                args.flag("force"));

        System.out.printf("Wrote %d sessions across %d symbols; %d failed%n",
                report.sessionsWritten(), report.succeeded(), report.failures().size());
        report.failures().forEach(f -> System.out.printf("  %-12s %s%n", f.symbol(), f.error()));
        reportSymbolsThatReturnedNothing(report);
        exitNonZeroOnTotalFailure(report);
    }

    /**
     * A scheduled run has to be able to tell a bad night from a broken setup.
     * Some symbols failing is routine and self-heals; nothing succeeding is a
     * problem that needs a person, so it leaves a non-zero status behind.
     */
    private static void exitNonZeroOnTotalFailure(IngestionReport report) {
        if (!report.totalFailure()) {
            return;
        }
        System.err.printf("%nEvery one of the %d symbols failed. This is not a quiet market day - "
                + "check credentials, connectivity and API entitlements.%n", report.symbolsRequested());
        report.failures().stream().findFirst()
                .ifPresent(first -> System.err.println("First error: " + first.error()));
        System.exit(1);
    }

    /**
     * A symbol nobody asked about because nothing went wrong. Worth a line: a
     * ticker that has been renamed answers successfully with no candles, and
     * without this it just quietly stops being collected.
     */
    private static void reportSymbolsThatReturnedNothing(IngestionReport report) {
        List<IngestionReport.SymbolResult> silent = report.returnedNothing();
        if (silent.isEmpty()) {
            return;
        }
        System.out.printf("%d symbol(s) returned no data while others did - check the trading symbol "
                + "against Groww's instrument list:%n", silent.size());
        silent.forEach(r -> System.out.printf("  %-12s no candles%n", r.symbol()));
    }

    private static void recompute(AppContext context, Args args) {
        LocalDate from = LocalDate.parse(args.require("from"));
        LocalDate to = args.date("to", LocalDate.now(context.clock().zone()));
        int recomputed = context.recomputeService()
                .recompute(from, to, context.config().intradayIntervalMinutes());
        System.out.printf("Recomputed %d sessions as %s%n", recomputed, context.detector().version());
    }

    private static void report(AppContext context, Args args) {
        String symbol = args.value("symbol").orElse(null);
        int months = args.integer("months", 6);
        LocalDate to = LocalDate.now(context.clock().zone());
        LocalDate from = to.minusMonths(months);

        List<OpportunityRow> rows = context.gainOpportunityRepository()
                .findRange(from, to, context.detector().version(), symbol);
        new HistoryReporter(context.clock()).report(symbol, from, to, rows);
    }

    private static void export(AppContext context, Args args) {
        LocalDate from = LocalDate.parse(args.require("from"));
        LocalDate to = args.date("to", LocalDate.now(context.clock().zone()));
        Path out = Path.of(args.value("out").orElse("opportunities.csv"));
        List<OpportunityRow> rows = context.gainOpportunityRepository()
                .findRange(from, to, context.detector().version(), args.value("symbol").orElse(null));
        new OpportunityCsvExporter(context.clock()).export(rows, out);
    }

    private static void hotWindows(AppContext context, Args args) {
        int lookbackDays = args.integer("lookback", context.config().hotWindowLookbackDays());
        LocalDate to = LocalDate.now(context.clock().zone());
        LocalDate from = to.minusDays(lookbackDays);

        List<OpportunityRow> rows = context.gainOpportunityRepository()
                .findForHotWindows(from, to, context.detector().version());
        List<HotWindow> windows = context.hotWindowCalculator().compute(rows, lookbackDays);
        context.hotWindowRepository().replaceAll(context.config().hotWindowBucketMinutes(), lookbackDays, windows);

        System.out.printf("%nComputed %d windows from %d opportunities over %d days%n%n",
                windows.size(), rows.size(), lookbackDays);
        System.out.printf("%-12s %-8s %8s %8s %10s %10s%n",
                "SYMBOL", "FROM", "HITS", "SESSIONS", "HIT-RATE", "LOWER-BND");
        System.out.println("-".repeat(62));
        windows.stream().limit(15).forEach(w -> System.out.printf(Locale.ROOT,
                "%-12s %-8s %8d %8d %9.1f%% %10.3f%n",
                w.symbol() == null ? "(market)" : w.symbol(),
                context.clock().sessionOpen().plusMinutes(w.bucketStartMinute()),
                w.hits(), w.sessions(), w.hitRate() * 100, w.hitRateLcb()));
        System.out.println();
    }

    /**
     * Turns a staged session into the canonical record: re-fetch the day now
     * that it is complete, then drop the staging rows it supersedes.
     *
     * <p>The monitor stages every tick so the dashboards can follow a session
     * live, but staged rows may be provisional. This is where the day stops
     * being provisional - and it is safe to run whether or not the monitor ran
     * at all.
     */
    private static void consolidate(AppContext context, Args args) {
        LocalDate sessionDate = args.date("date", LocalDate.now(context.clock().zone()));
        AppConfig config = context.config();

        int staged = context.liveCandleRepository().countForSession(sessionDate);
        // What the market-day daemon staged: the stocks held and the ones traded that day, as well as the configured list.
        java.util.Set<String> symbols = new java.util.LinkedHashSet<>(config.stockSymbols());
        symbols.addAll(context.heldSymbols());
        context.profiles().forEach(profile -> profile.tradeRepository().findRange(sessionDate, sessionDate)
                .forEach(trade -> symbols.add(trade.symbol())));
        IngestionReport report = context.ingestionService().ingest(List.copyOf(symbols),
                config.exchange(), config.segment(), sessionDate, sessionDate,
                config.intradayIntervalMinutes(), "consolidate", true);
        int cleared = context.liveCandleRepository().deleteConsolidated();
        int windowsCleared = context.liveOpportunityRepository().deleteForSession(sessionDate);

        System.out.printf("Consolidated %s: %d sessions written, %d staged candles cleared "
                        + "(%d were staged), %d staged windows cleared%n",
                sessionDate, report.sessionsWritten(), cleared, staged, windowsCleared);
        report.failures().forEach(f -> System.out.printf("  %-12s %s%n", f.symbol(), f.error()));
        exitNonZeroOnTotalFailure(report);
    }

    /**
     * Refreshes the 52-week range from daily-interval candles.
     *
     * <p>One request per symbol, so it is cheap enough to run weekly. It is
     * separate from the intraday ingestion because the two work at different
     * resolutions over different horizons.
     */
    private static void week52(AppContext context, Args args) {
        int days = args.integer("days", 365);
        AppConfig config = context.config();
        CandleDataClient client = context.wideRangeCandleDataClient();
        LocalDateTime end = LocalDateTime.now(context.clock().zone());
        LocalDateTime start = end.minusDays(days);

        int updated = 0;
        int failed = 0;
        for (String symbol : config.stockSymbols()) {
            try {
                List<Candle> candles = client.fetchCandles(symbol, config.exchange(), config.segment(),
                        start, end, 1440).candles();
                if (candles.isEmpty()) {
                    failed++;
                    continue;
                }
                double high = candles.stream().mapToDouble(Candle::high).max().orElseThrow();
                double low = candles.stream().mapToDouble(Candle::low).min().orElseThrow();
                long instrumentId = context.instrumentRepository()
                        .findOrCreate(symbol, config.exchange(), config.segment());
                context.week52Repository().upsert(instrumentId, high, low, candles.size(),
                        context.clock().sessionDateOf(candles.getFirst().epochSeconds()),
                        context.clock().sessionDateOf(candles.getLast().epochSeconds()));
                updated++;
            } catch (RuntimeException e) {
                System.err.printf("  %-12s %s%n", symbol, e.getMessage());
                failed++;
            }
        }
        System.out.printf("52-week range refreshed for %d symbols over %d days (%d failed)%n",
                updated, days, failed);
    }

    /**
     * Writes down tonight's shortlist, the highest trend scores among complete sessions, so the Watchlist
     * can show how past shortlists did on the session that followed. It reads only what the session
     * ingest has already stored, so it belongs right after that step and before anything slow.
     */
    private static void watchlist(AppContext context, Args args) {
        LocalDate asOf = args.date("date",
                context.tradingCalendar().previousTradingDay(LocalDate.now(context.clock().zone()).plusDays(1)));
        int top = args.integer("top", context.config().watchlistTop());

        List<WatchlistPickRepository.Pick> picks = context.watchlistService().logEvening(asOf, top);
        if (picks.isEmpty()) {
            System.err.printf("No symbol has a score for the session of %s - is it ingested, and are there "
                    + "twenty sessions behind it?%n", asOf);
            System.exit(1);
        }
        System.out.printf("Shortlist from the session of %s, for the session after it:%n", asOf);
        System.out.printf("  %-4s %-12s %8s %10s %9s %8s %7s%n",
                "RANK", "SYMBOL", "SCORE", "CLOSE", "VS SMA20", "5-DAY", "RSI");
        picks.forEach(p -> System.out.printf(Locale.ROOT, "  %-4d %-12s %8.2f %10s %8s%% %7s%% %7s%n",
                p.rank(), p.symbol(), p.score(), number(p.close(), 2), number(p.pctAboveSma20(), 1),
                number(p.ret5(), 1), number(p.rsi14(), 0)));
    }

    private static void watchlistReplay(AppContext context, Args args) {
        LocalDate from = LocalDate.parse(args.require("from"));
        LocalDate to = args.date("to", LocalDate.now(context.clock().zone()));
        int top = args.integer("top", context.config().watchlistTop());

        int written = context.watchlistService().replay(from, to, top);
        System.out.printf("Rebuilt the shortlist for %d evenings between %s and %s%n", written, from, to);
    }

    private static String number(Double value, int decimals) {
        return value == null ? "-" : String.format(Locale.ROOT, "%." + decimals + "f", value);
    }

    private static void evaluate(AppContext context, Args args) {
        LocalDate sessionDate = args.date("date",
                context.tradingCalendar().previousTradingDay(LocalDate.now(context.clock().zone()).plusDays(1)));
        int scored = context.predictionEvaluator().evaluate(sessionDate);
        System.out.printf("Scored %d predictions for %s%n", scored, sessionDate);
    }
}
