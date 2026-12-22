package com.stockanalyzer;

import com.stockanalyzer.alert.AlertEngine;
import com.stockanalyzer.client.GttReader;
import com.stockanalyzer.config.AppConfig;
import com.stockanalyzer.stoploss.GttPrices;
import com.stockanalyzer.stoploss.StopLossPlanner;
import com.stockanalyzer.stoploss.StopLossService;
import com.stockanalyzer.store.StopLossRepository;
import com.stockanalyzer.util.Args;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * The stops to sell held shares at in the next session, for every account, each with what it rests on: printed (the
 * evening log keeps them) and sent as notifications. Reads only the database; run it after the CAN SLIM scan has stored
 * the day's bars.
 *
 * <pre>
 *   suggest [--date YYYY-MM-DD]   the stops after that session (default today), kept for the Watchlist page with the
 *                                 GTT trigger and limit to set for each
 *   ... --no-notify               print and keep them only
 *   gtts                          read every account's active GTTs from Groww, for the Watchlist page to set beside the
 *                                 stops (reads only: nothing is set, changed or cancelled at Groww)
 * </pre>
 */
public final class StopLossMain {

    public static void main(String[] args) {
        Args parsed = Args.parse(args);
        String command = parsed.command("suggest");
        if (!command.equals("suggest") && !command.equals("gtts")) {
            System.err.println("Unknown command: " + command);
            System.err.println("Try: suggest [--date YYYY-MM-DD] [--no-notify] | gtts");
            System.exit(2);
        }
        if (command.equals("gtts")) {
            System.exit(readGtts());
        }
        try (AppContext context = new AppContext(AppConfig.load())) {
            LocalDate date = parsed.date("date", LocalDate.now(ZoneId.of("Asia/Kolkata")));
            StopLossService.Report report = context.stopLossService().suggest(date);
            boolean manyAccounts = context.profiles().size() > 1;

            System.out.printf("Stops for the next session, %s, from the daily bars to %s: %d holdings%n",
                    report.nextSession(), report.sessionDate(), report.suggestions().size());
            System.out.printf("%-10s %-12s %8s %9s %9s %9s %6s %8s %10s  %s%n", "ACCOUNT", "SYMBOL", "QTY", "COST",
                    "CLOSE", "STOP", "UNDER", "VS COST", "AT RISK", "BASIS");
            for (StopLossService.Suggestion s : report.suggestions()) {
                StopLossPlanner.Plan plan = s.plan();
                if (plan == null) {
                    System.out.printf("%-10s %-12s %8s %9.2f  %s%n", s.account(), s.symbol(), quantity(s.quantity()),
                            s.averageCost(), s.problem());
                    continue;
                }
                Double vsCost = plan.stopVsCostPct();
                System.out.printf("%-10s %-12s %8s %9.2f %9.2f %9.2f %5.1f%% %8s %10.0f  %s%n", s.account(), s.symbol(),
                        quantity(s.quantity()), s.averageCost(), plan.close(), plan.stop(), plan.pctUnderClose(),
                        vsCost == null ? "-" : String.format(Locale.ROOT, "%+.1f%%", vsCost), s.rupeesAtRisk(),
                        plan.basis().label());
                System.out.println("    why: " + plan.why());
                if (!plan.supports().isEmpty()) {
                    System.out.println("    supports: " + plan.supports().stream()
                            .map(support -> String.format(Locale.ROOT, "%s %.2f -> stop %.2f%s",
                                    support.basis().label(), support.level(), support.stop(),
                                    support.usable() ? "" : " (" + support.unusable() + ")"))
                            .collect(Collectors.joining("; ")));
                }
                if (s.problem() != null) {
                    System.out.println("    note: " + s.problem());
                }
            }

            GttPrices prices = context.gttPrices();
            List<StopLossRepository.StoredStop> kept = new ArrayList<>();
            for (StopLossService.Suggestion s : report.suggestions()) {
                StopLossPlanner.Plan plan = s.plan();
                if (plan != null) {
                    GttPrices.Prices gtt = prices.forStop(plan.stop());
                    kept.add(new StopLossRepository.StoredStop(s.account(), s.symbol(), report.sessionDate(),
                            report.nextSession(), s.quantity(), plan.close(), plan.stop(), gtt.trigger().doubleValue(),
                            gtt.limit().doubleValue(), plan.basis().label()));
                }
            }
            context.stopLossRepository().saveSuggestions(kept);
            System.out.printf("Kept %d stops for the Watchlist page.%n", kept.size());

            if (parsed.flag("no-notify")) {
                System.out.println("Not notified (--no-notify).");
                return;
            }
            AlertEngine alerts = context.alertEngine();
            long now = System.currentTimeMillis() / 1000;
            int sent = 0;
            for (StopLossService.Suggestion s : report.suggestions()) {
                if (alerts.fire(StopLossService.alert(report, s, manyAccounts ? s.account() : null, now))) {
                    sent++;
                }
            }
            System.out.printf("Notified %d; %d already sent with the same stop.%n", sent,
                    report.suggestions().size() - sent);
        }
    }

    /**
     * Reads every account's active GTTs and keeps them. An account whose reading fails keeps its last good one, marked
     * with the failure; the exit status is 1 when any account failed.
     */
    private static int readGtts() {
        try (AppContext context = new AppContext(AppConfig.load())) {
            int failed = 0;
            for (ProfileContext profile : context.profiles()) {
                long now = System.currentTimeMillis() / 1000;
                try {
                    List<GttReader.Gtt> gtts = context.gttReader(profile).activeGtts();
                    context.stopLossRepository().replaceGtts(profile.name(), gtts, now);
                    long stopLosses = gtts.stream().filter(g -> "SELL".equals(g.transactionType())
                            && "DOWN".equals(g.triggerDirection())).count();
                    System.out.printf("%s: %d active GTTs, %d of them stop-loss sells.%n", profile.name(), gtts.size(),
                            stopLosses);
                } catch (RuntimeException e) {
                    failed++;
                    String problem = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                    context.stopLossRepository().gttReadFailed(profile.name(), problem, now);
                    System.out.printf("%s: GTTs not read: %s%n", profile.name(), problem);
                }
            }
            return failed == 0 ? 0 : 1;
        }
    }

    private static String quantity(double quantity) {
        return quantity == Math.rint(quantity) ? String.valueOf((long) quantity)
                : String.format(Locale.ROOT, "%.2f", quantity);
    }
}
