package com.stockanalyzer;

import com.stockanalyzer.canslim.CanSlimReport;
import com.stockanalyzer.canslim.CompanyProfileService;
import com.stockanalyzer.config.AppConfig;
import com.stockanalyzer.report.CanSlimReporter;
import com.stockanalyzer.util.Args;

import java.util.List;
import java.util.Locale;

/**
 * CAN SLIM entry point: screen for growth stocks, then read each one's chart
 * against O'Neil's buy and sell rules.
 *
 * <pre>
 *   scan                       run the configured screener.in query and score the results
 *   scan --query "..."         a different query for this run
 *   scan --no-screener         holdings and the configured universe only: sell signals, no new candidates
 *   ... --all                  list every scored stock, not only those with a signal
 *   ... --market               also price and rank every listed NSE/BSE equity (canslim.market.enabled=true
 *                              does this on every scan; --no-market skips it for one)
 *   ... --limit N              with --market, only about N listings spread through the list: a trial run
 *   ... --top N                list the N strongest stocks by RS rating (50 for a market scan)
 *   bases                      mark the bases of every stock the latest scan scored, for the boxes on CAN SLIM's chart,
 *                              from the daily bars held (a scan does this for the stocks it scores; this is for the
 *                              ones scanned before the boxes existed, or after the bars were mended). No broker
 *   profiles                   read the tracked symbols' screener.in pages for the Candles and Calls page's
 *                              company details: the stalest first, at most company.profile.max.pages.per.run
 *                              (by hand: the evening batch no longer runs it)
 *   profiles --symbol S        one company, now, whatever its copy's age
 *   profiles --max-pages N     a different budget for this run; 0 reads every company that is due
 *   profiles --sweep --max-pages N
 *                              the next N companies in a rotation over every stock the database holds (default 100):
 *                              never-read first, then the oldest copy, so none is asked about twice until all have been
 *                              read once. What ops/bin/screener-sweep.sh runs, at its own, slower pace
 *   summary --symbol S         read screener.in's AI summary of S's latest earnings call into Company Details, with
 *                              the signed-in session (SCREENER_SESSION_ID); --call 2026-10 for another listed call,
 *                              --again to read one already held. A free account may open 10 in 30 days.
 *   markets --institutional    only the institutional flows below, with no broker login: what ops/bin/flows.sh runs in
 *                              the evening, once NSE has published the day's figures
 *   markets                    read the US 10- and 2-year yields (the Treasury), Brent and WTI (the EIA's, via the
 *                              open oil-prices dataset) and MCX crude oil, gold and silver (Groww's candles of their
 *                              futures), for the Bonds and Commodities page; and NSDL's FPI flows, NSE's FII and DII
 *                              cash-market flows and its participant-wise index-futures positions, for the
 *                              Institutional Investment page. Both pages are linked from CAN SLIM's header
 *   marketwatch                the members of the indices on the Market Watch page (marketwatch.indices); the daily
 *                              bars of every stock (members and the market) whose bars do not reach back
 *                              marketwatch.history.days, so each day there has a year behind it for 52-week highs and
 *                              200 sessions for the averages; the indices' own bars and RSI; the market's breadth
 *   marketwatch --no-bars      the members and the breadth from the bars held, reading nothing from the broker
 *   industries                 NSE's industry classification of every NSE-listed stock asked for industries.max.age.days
 *                              ago or more (or never), one request every nse.quote.pause.millis: what the monthly run
 *                              does. [--max-age-days N] [--limit N]; exit 1 when NSE refused and the run stopped
 *   announcements              NSE's corporate announcements for the Announcements page: today's list, and every day of
 *                              the last nse.announcements.days not read since it settled; what ops/bin/announcements.sh
 *                              runs hourly. [--days N]; --remark marks every one held again after a change of the rules
 * </pre>
 *
 * Without a screener.in session the query is skipped (noted in the report), and
 * holdings and the configured symbols are scored from public company pages.
 * Exit status 3 means a configured session was rejected and needs renewing; 1,
 * that the query failed for another reason. Either way the rest of the scan ran.
 */
public final class CanSlimMain {

    public static void main(String[] args) {
        Args parsed = Args.parse(args);
        String command = parsed.command("scan");
        if (command.equals("bases")) {
            try (AppContext context = new AppContext(AppConfig.load())) {
                int marked = context.baseMarker().refreshLatest();
                System.out.printf("Marked %d bases on the chart of the stocks the latest scan scored.%n", marked);
            }
            return;
        }
        if (command.equals("profiles")) {
            profiles(parsed);
            return;
        }
        if (command.equals("markets")) {
            markets(parsed);
            return;
        }
        if (command.equals("summary")) {
            summary(parsed);
            return;
        }
        if (command.equals("marketwatch")) {
            marketWatch(parsed);
            return;
        }
        if (command.equals("industries")) {
            industries(parsed);
            return;
        }
        if (command.equals("announcements")) {
            announcements(parsed);
            return;
        }
        if (!command.equals("scan")) {
            System.err.println("Unknown command: " + command);
            System.err.println("Try: scan [--query \"...\"] [--no-screener] [--market] [--limit N] [--top N] [--all]"
                    + " | bases | profiles [--symbol S] [--max-pages N] [--max-other-pages N] | markets [--institutional]"
                    + " | summary --symbol S [--call YYYY-MM] [--again] | marketwatch [--no-bars]"
                    + " | industries [--max-age-days N] [--limit N]"
                    + " | announcements [--days N] [--remark]");
            System.exit(2);
        }

        AppConfig config = AppConfig.load();
        String query = parsed.flag("no-screener") ? null
                : parsed.value("query").orElse(config.canSlimQuery());
        if (!parsed.flag("no-screener") && (query == null || query.isBlank())) {
            System.err.println("No screener query: set canslim.screener.query, pass --query, or use --no-screener.");
            System.exit(2);
        }

        boolean market = parsed.flag("market") || (config.canSlimMarketEnabled() && !parsed.flag("no-market"));
        try (AppContext context = new AppContext(config)) {
            CanSlimReport report = context.canSlimService().scan(query,
                    market ? context.canSlimMarket(parsed.integer("limit", 0)) : null);
            new CanSlimReporter(System.out).report(report, parsed.flag("all"),
                    parsed.integer("top", market ? config.canSlimMarketTop() : 0));
            // The scan has been stored and printed either way. A query that failed after a session was
            // configured is the one thing a person has to act on, so it leaves a status behind.
            if (report.screenerFailed()) {
                System.exit(report.needsLogin() ? 3 : 1);
            }
        }
    }

    /**
     * Reads one company's concall summary on request. Exit status 3 means the session was refused and needs renewing,
     * 1 that the summary could not be read for another reason (no summary for that call, screener.in unreachable).
     */
    private static void summary(Args parsed) {
        AppConfig config = AppConfig.load();
        String symbol = parsed.require("symbol").toUpperCase(Locale.ROOT);
        java.time.YearMonth call = parsed.value("call").map(java.time.YearMonth::parse).orElse(null);
        try (AppContext context = new AppContext(config)) {
            com.stockanalyzer.canslim.ConcallSummaryService.Result result =
                    context.concallSummaryService().read(symbol, call, parsed.flag("again"));
            String month = result.call().getMonth().getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH)
                    + " " + result.call().getYear();
            if (result.heldSince() != null) {
                System.out.printf("%s: the %s call's summary is already on Company Details (read %s); none of the "
                                + "allowance used. --again reads it afresh.%n", symbol, month,
                        java.time.Instant.ofEpochSecond(result.heldSince()).atZone(java.time.ZoneId.of("Asia/Kolkata"))
                                .toLocalDate());
                return;
            }
            System.out.printf("%s: the %s call's summary, %d lines, is now on Company Details.%n",
                    symbol, month, result.lines());
            if (result.viewed() != null && result.allowance() != null) {
                System.out.printf("screener.in: %d of %d summaries opened in the last 30 days.%n",
                        result.viewed(), result.allowance());
            }
        } catch (com.stockanalyzer.canslim.ScreenerException e) {
            System.err.println(symbol + ": " + e.getMessage());
            System.exit(e.needsLogin() ? 3 : 1);
        }
    }

    /**
     * Reads the members of the indices Market Watch follows, then the daily bars they lack. An index whose list could
     * not be read keeps the members it had; only a run that read no list at all, or tried bars and read none, leaves a
     * failing status for the evening log.
     */
    private static void marketWatch(Args parsed) {
        AppConfig config = AppConfig.load();
        List<com.stockanalyzer.marketwatch.MarketWatchService.Index> indices = config.marketWatchIndices().stream()
                .map(name -> {
                    String[] symbol = config.marketWatchIndexSymbol(name);
                    return new com.stockanalyzer.marketwatch.MarketWatchService.Index(name,
                            config.marketWatchMembers(name), symbol == null ? null : symbol[1],
                            symbol == null ? null : symbol[0]);
                })
                .toList();
        try (AppContext context = new AppContext(config)) {
            com.stockanalyzer.marketwatch.MarketWatchService.Report report =
                    context.marketWatchService().refresh(indices, !parsed.flag("no-bars"));
            for (com.stockanalyzer.marketwatch.MarketWatchService.IndexResult index : report.indices()) {
                System.out.printf("%-20s %s%n", index.index(), index.error() == null
                        ? index.members() + " members, from " + index.source()
                        : "not read: " + index.error() + " (kept the " + index.members() + " held)");
            }
            if (report.dropped() > 0) {
                System.out.printf("%d index(es) no longer in marketwatch.indices dropped%n", report.dropped());
            }
            var bars = report.bars();
            if (bars != null) {
                System.out.printf("Daily bars: %d stocks (the indices' and the market's), %d read now (back to %d days),"
                                + " %d could not be%s%n",
                        bars.stocks(), bars.read(), config.marketWatchHistoryDays(), bars.failures().size(),
                        bars.stopped() ? "; stopped after " + bars.failures().size()
                                + " failures in a row, the rest are left for the next run" : "");
                bars.failures().stream().limit(10).forEach(failure -> System.out.println("  " + failure));
            }
            for (var index : report.indexBars()) {
                System.out.printf("%-20s %s%n", index.index(), index.error() != null ? "own bars not read: " + index.error()
                        : String.format("own bars: %d sessions to %s, RSI(14) %.1f", index.sessions(), index.latest(),
                        index.rsi() == null ? Double.NaN : index.rsi()));
            }
            System.out.printf("Market breadth worked out for %d sessions%n", report.breadthSessions());
            boolean noList = !report.indices().isEmpty()
                    && report.indices().stream().allMatch(index -> index.error() != null);
            boolean noBars = bars != null && bars.read() == 0 && !bars.failures().isEmpty();
            if (noList || noBars) {
                System.exit(1);
            }
        }
    }

    /**
     * Reads the bond yields, commodity prices and institutional flows, or with {@code --institutional} only the flows
     * (no broker login: the later evening runs that catch NSE's figures once published). A series that could not be read
     * is reported and the others are still read; only a run that read none of them leaves a failing status for the
     * evening log.
     */
    private static void markets(Args parsed) {
        AppConfig config = AppConfig.load();
        try (AppContext context = new AppContext(config)) {
            List<com.stockanalyzer.markets.MarketSeriesService.Result> results = context.marketSeriesService()
                    .refresh(com.stockanalyzer.markets.MarketSources.selection(parsed.flag("institutional")),
                            config.marketsHistoryDays());
            for (com.stockanalyzer.markets.MarketSeriesService.Result result : results) {
                System.out.printf("%-14s %s%n", result.series(), result.error() != null ? "not read: " + result.error()
                        : result.stored() + " readings, newest " + result.latest());
            }
            if (!results.isEmpty() && results.stream().allMatch(result -> result.error() != null)) {
                System.exit(1);
            }
        }
    }

    /** NSE's industry classification for the NSE-listed stocks that are due, at NSE's pace. */
    private static void industries(Args parsed) {
        AppConfig config = AppConfig.load();
        try (AppContext context = new AppContext(config)) {
            com.stockanalyzer.sector.IndustryRefresh.Result result = context.industryRefresh().refresh(
                    parsed.integer("max-age-days", config.industriesMaxAgeDays()), parsed.integer("limit", 0));
            System.out.printf("NSE industries: %d due, %d read (%d classified, %d with none), %d refused%s%n",
                    result.due(), result.asked(), result.classified(), result.none(), result.refused(),
                    result.stopped() ? "; stopped, " + (result.due() - result.asked()) + " left for the next run" : "");
            if (!result.unmatched().isEmpty()) {
                System.out.println("Sectors that match none of the 22: " + result.unmatched());
            }
            if (result.stopped()) {
                System.exit(1);
            }
        }
    }

    /** NSE's corporate announcements: the days not yet read, or, with --remark, every mark worked out again. */
    private static void announcements(Args parsed) {
        AppConfig config = AppConfig.load();
        try (AppContext context = new AppContext(config)) {
            if (parsed.flag("remark")) {
                com.stockanalyzer.announcements.AnnouncementMarker marker =
                        new com.stockanalyzer.announcements.AnnouncementMarker();
                int changed = context.announcementRepository().remark(marker::mark);
                System.out.printf("NSE announcements: %d marks changed%n", changed);
                return;
            }
            com.stockanalyzer.announcements.AnnouncementPoller.Result result = context.announcementPoller()
                    .poll(parsed.integer("days", config.nseAnnouncementsDays()));
            System.out.printf("NSE announcements: %d days due, %d read (%d announcements), %d failed%s%n",
                    result.daysDue(), result.daysRead(), result.announcements(), result.failures(),
                    result.stopped() ? "; stopped, the rest left for the next run" : "");
            if (result.stopped() || (result.daysDue() > 0 && result.daysRead() == 0)) {
                System.exit(1);
            }
        }
    }

    /**
     * Refreshes the company profiles the Candles and Calls page shows. A run that read nothing because
     * screener.in refused leaves a failing status for the evening log; one that simply had nothing due, or
     * stopped after reading some, does not: what is left is picked up on a later night.
     */
    private static void profiles(Args parsed) {
        AppConfig config = AppConfig.load();
        boolean one = parsed.has("symbol");
        if (parsed.flag("sweep")) {
            sweepProfiles(parsed, config);
            return;
        }
        try (AppContext context = new AppContext(config)) {
            List<String> symbols = one ? List.of(parsed.require("symbol").toUpperCase(Locale.ROOT))
                    : config.stockSymbols();
            int maxPages = parsed.integer("max-pages", one ? 0 : config.companyProfileMaxPagesPerRun());
            CompanyProfileService.Result result = context.companyProfileService()
                    .refresh(symbols, maxPages, config.companyProfileRefreshDays() * 86_400L, one);
            System.out.printf("Company profiles: %d read, %d with nothing on screener.in, %d still due%n",
                    result.fetched(), result.withoutProfile(), result.notAttempted());
            if (result.stoppedBy() != null) {
                System.out.println("Stopped early: " + result.stoppedBy());
                if (result.fetched() == 0 && result.withoutProfile() == 0) {
                    System.exit(1);
                }
                return;
            }
            if (!one) {
                untrackedProfiles(parsed, config, context, symbols);
            }
        }
    }

    /**
     * A turn of the rotation over the whole market (see {@link CompanyProfileService#sweep}), for the page budget
     * given with {@code --max-pages}. A refusal from screener.in ends it with a failing status only when it read
     * nothing at all, as the other profile rounds do.
     */
    private static void sweepProfiles(Args parsed, AppConfig config) {
        int maxPages = parsed.integer("max-pages", 100);
        if (maxPages < 1) {
            System.err.println("--sweep needs --max-pages of at least 1: the whole market is thousands of pages");
            System.exit(2);
        }
        try (AppContext context = new AppContext(config)) {
            CompanyProfileService.Result result = context.companyProfileService()
                    .sweep(tradedSymbols(context), maxPages);
            System.out.printf("Company profiles swept: %d read, %d with nothing on screener.in%n",
                    result.fetched(), result.withoutProfile());
            if (result.stoppedBy() != null) {
                System.out.println("Stopped early: " + result.stoppedBy());
                if (result.fetched() == 0 && result.withoutProfile() == 0) {
                    System.exit(1);
                }
            }
        }
    }

    /** Traded in any account: company details are stock data, the same for every account. */
    private static List<String> tradedSymbols(AppContext context) {
        return context.profiles().stream()
                .flatMap(profile -> profile.tradeRepository().findAllOrdered().stream())
                .map(trade -> trade.symbol()).distinct().toList();
    }

    /**
     * The slow round over every other symbol the database holds, a few pages a run: stocks you have traded
     * first, then the never-read, then the oldest copies, each read again after three months. Not read when
     * screener.in refused the first round; a refusal here only ends the round, since the rest is picked up
     * on a later night, so it never fails the evening log.
     */
    private static void untrackedProfiles(Args parsed, AppConfig config, AppContext context, List<String> tracked) {
        int maxPages = parsed.integer("max-other-pages", config.companyProfileUntrackedMaxPagesPerRun());
        if (maxPages <= 0) {
            return;
        }
        List<String> traded = tradedSymbols(context);
        CompanyProfileService.Result result = context.companyProfileService().refreshUntracked(tracked, traded,
                maxPages, config.companyProfileUntrackedRefreshDays() * 86_400L);
        System.out.printf("Company profiles of other symbols: %d read, %d with nothing on screener.in, %d still due%n",
                result.fetched(), result.withoutProfile(), result.notAttempted());
        if (result.stoppedBy() != null) {
            System.out.println("Stopped early: " + result.stoppedBy());
        }
    }
}
