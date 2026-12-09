package com.stockanalyzer;

import com.stockanalyzer.config.AppConfig;
import com.stockanalyzer.util.Args;
import com.stockanalyzer.wedgepop.WedgePopReading;
import com.stockanalyzer.wedgepop.WedgePopService;
import com.stockanalyzer.wedgepop.WedgePopSignal;

import java.util.List;
import java.util.Map;

/**
 * The Wedge Pop scan: reads Oliver Kell's Wedge Pop from the daily bars held for every stock and stores the readings
 * for the Wedge Pop page. Needs no broker and no website; run it after the CAN SLIM scan has stored the day's bars.
 *
 * <pre>
 *   scan        read every stock and store the readings (the default)
 *   ... --all   list every stock with something to show, not only the buys, the near pivots, the pullbacks and the sells
 * </pre>
 */
public final class WedgePopMain {

    private static final List<WedgePopSignal> LISTED = List.of(WedgePopSignal.BUY_RANGE, WedgePopSignal.NEAR_PIVOT,
            WedgePopSignal.PULLBACK, WedgePopSignal.SELL_FAILED, WedgePopSignal.SELL_WEDGE_DROP, WedgePopSignal.SELL_TOP);

    public static void main(String[] args) {
        Args parsed = Args.parse(args);
        String command = parsed.command("scan");
        if (!command.equals("scan")) {
            System.err.println("Unknown command: " + command);
            System.err.println("Try: scan [--all]");
            System.exit(2);
        }
        try (AppContext context = new AppContext(AppConfig.load())) {
            WedgePopService.Summary summary = context.wedgePopService().scan();
            System.out.printf("Wedge Pop as of %s: %d stocks read of %d with daily bars; left out %s%n",
                    summary.asOf(), summary.scanned(), summary.listed(), summary.leftOut());
            System.out.printf("Popped in the last sessions: %d; in the buy range: %d; near the pivot: %d; "
                            + "pulled back: %d; sell signals: %d%n", summary.recentPops(),
                    count(summary, WedgePopSignal.BUY_RANGE), count(summary, WedgePopSignal.NEAR_PIVOT),
                    count(summary, WedgePopSignal.PULLBACK), count(summary, WedgePopSignal.SELL_FAILED)
                            + count(summary, WedgePopSignal.SELL_WEDGE_DROP) + count(summary, WedgePopSignal.SELL_TOP));
            System.out.println();
            System.out.printf("%-16s %-12s %10s  %s%n", "SIGNAL", "SYMBOL", "CLOSE", "WHY");
            boolean all = parsed.flag("all");
            for (WedgePopSignal signal : WedgePopSignal.values()) {
                if (!all && !LISTED.contains(signal)) {
                    continue;
                }
                for (Map.Entry<String, WedgePopReading> entry : summary.readings().entrySet()) {
                    WedgePopReading reading = entry.getValue();
                    if (reading.signal() == signal) {
                        System.out.printf("%-16s %-12s %10.2f  %s%n", signal, entry.getKey(), reading.close(),
                                reading.reason());
                    }
                }
            }
        }
    }

    private static int count(WedgePopService.Summary summary, WedgePopSignal signal) {
        return summary.signals().getOrDefault(signal, 0);
    }
}
