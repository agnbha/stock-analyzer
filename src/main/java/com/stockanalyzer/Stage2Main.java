package com.stockanalyzer;

import com.stockanalyzer.config.AppConfig;
import com.stockanalyzer.stage2.Stage2Reading;
import com.stockanalyzer.stage2.Stage2Service;
import com.stockanalyzer.stage2.Stage2Signal;
import com.stockanalyzer.util.Args;

import java.util.Map;

/**
 * The Stage 2 scan: the stocks in the top 200 by MDT and MDT30 whose close is at or above the 10-day EMA, the 10 at or
 * above the 20 and the 20 above the 50, and where each stands against its EMAs. Reads only the daily bars held; run it
 * after the CAN SLIM scan has stored the day's bars.
 *
 * <pre>
 *   scan                read the latest complete session and store its Stage 2 stocks (the default)
 *   ... --backfill N    read the N sessions before it too, those not stored yet (the marks of past pullbacks)
 *   ... --all           list every Stage 2 stock, not only the pullbacks and the ones near the 10-day EMA
 * </pre>
 */
public final class Stage2Main {

    public static void main(String[] args) {
        Args parsed = Args.parse(args);
        String command = parsed.command("scan");
        if (!command.equals("scan")) {
            System.err.println("Unknown command: " + command);
            System.err.println("Try: scan [--backfill N] [--all]");
            System.exit(2);
        }
        try (AppContext context = new AppContext(AppConfig.load())) {
            Stage2Service.Summary summary = context.stage2Service().scan(Math.max(0, parsed.integer("backfill", 0)));
            System.out.printf("Stage 2 as of %s: %d stocks ranked by MDT and MDT30 of %d with daily bars; "
                    + "%d in Stage 2 (%d earlier sessions read)%n", summary.asOf(), summary.ranked(), summary.listed(),
                    summary.members().size(), summary.sessionsBackfilled());
            System.out.printf("Pulled back to the 10-day EMA: %d; to the 20-day: %d; to the 50-day: %d; "
                            + "near the 10-day: %d; extended: %d%n", summary.count(Stage2Signal.AT_EMA10),
                    summary.count(Stage2Signal.AT_EMA20), summary.count(Stage2Signal.AT_EMA50),
                    summary.count(Stage2Signal.NEAR_EMA10), summary.count(Stage2Signal.IN_STAGE2));
            System.out.println();
            System.out.printf("%-11s %-12s %10s %10s %7s %7s%n", "SIGNAL", "SYMBOL", "CLOSE", "PIVOT", "MDT#", "MDT30#");
            boolean all = parsed.flag("all");
            for (Stage2Signal signal : Stage2Signal.values()) {
                if (!all && signal == Stage2Signal.IN_STAGE2) {
                    continue;
                }
                for (Map.Entry<String, Stage2Reading> entry : summary.members().entrySet()) {
                    Stage2Reading r = entry.getValue();
                    if (r.signal() == signal) {
                        System.out.printf("%-11s %-12s %10.2f %10.2f %7d %7d%n", signal, entry.getKey(),
                                r.measures().close(), r.standing().pivot(), r.mdtRank(), r.mdt30Rank());
                    }
                }
            }
        }
    }
}
