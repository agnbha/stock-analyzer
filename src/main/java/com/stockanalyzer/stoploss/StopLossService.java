package com.stockanalyzer.stoploss;

import com.stockanalyzer.canslim.DailyBar;
import com.stockanalyzer.intraday.TradingCalendar;
import com.stockanalyzer.model.Alert;
import com.stockanalyzer.model.AlertSeverity;
import com.stockanalyzer.model.Instrument;
import com.stockanalyzer.store.DailyBarRepository;
import com.stockanalyzer.store.HeldStockRepository;
import com.stockanalyzer.store.InstrumentRepository;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * The stops for every account's held shares in the next session, each with what it rests on, worked out after the
 * close from the daily bars the evening's scan has stored. Reads only the database; the notifications are the caller's.
 */
public final class StopLossService {

    static final String RULE = "stoploss.next.session";
    private static final List<String> EXCHANGES = List.of("NSE", "BSE");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH);

    /**
     * One holding's stop.
     *
     * @param plan    the stop and its basis; null when it could not be worked out
     * @param problem why there is no plan, or a caution about it (bars older than the session); null when none
     */
    public record Suggestion(String account, String symbol, double quantity, double averageCost,
                             StopLossPlanner.Plan plan, String problem) {

        /** What the shares would make or lose against the close if the stop sold them, in rupees. */
        public double rupeesAtRisk() {
            return plan == null ? 0 : (plan.close() - plan.stop()) * quantity;
        }
    }

    public record Report(LocalDate sessionDate, LocalDate nextSession, List<Suggestion> suggestions) {
    }

    private final HeldStockRepository held;
    private final InstrumentRepository instruments;
    private final DailyBarRepository dailyBars;
    private final TradingCalendar calendar;
    private final StopLossPlanner planner;
    private final String segment;

    public StopLossService(HeldStockRepository held, InstrumentRepository instruments, DailyBarRepository dailyBars,
                           TradingCalendar calendar, StopLossCriteria criteria, String segment) {
        this.held = held;
        this.instruments = instruments;
        this.dailyBars = dailyBars;
        this.calendar = calendar;
        this.planner = new StopLossPlanner(criteria);
        this.segment = segment;
    }

    /** The stops for the session after {@code sessionDate}, from the bars up to and including it. */
    public Report suggest(LocalDate sessionDate) {
        List<Suggestion> suggestions = new ArrayList<>();
        for (HeldStockRepository.HeldStock stock : held.heldNow()) {
            suggestions.add(suggest(stock, sessionDate));
        }
        return new Report(sessionDate, nextSession(sessionDate), List.copyOf(suggestions));
    }

    private Suggestion suggest(HeldStockRepository.HeldStock stock, LocalDate sessionDate) {
        List<DailyBar> bars = List.of();
        for (String exchange : EXCHANGES) {
            Optional<Instrument> instrument = instruments.find(stock.symbol(), exchange, segment);
            if (instrument.isPresent()) {
                bars = dailyBars.find(instrument.get().id()).stream()
                        .filter(bar -> bar.close() > 0 && bar.high() > 0 && bar.low() > 0)
                        .filter(bar -> !bar.date().isAfter(sessionDate))
                        .toList();
                if (!bars.isEmpty()) {
                    break;
                }
            }
        }
        if (bars.isEmpty()) {
            return new Suggestion(stock.profile(), stock.symbol(), stock.quantity(), stock.averageCost(), null,
                    "no daily bars held, so no stop worked out");
        }
        StopLossPlanner.Plan plan = planner.plan(bars, stock.averageCost());
        String problem = null;
        if (plan.asOf().isBefore(sessionDate) && calendar.isTradingDay(sessionDate)) {
            problem = "the latest bar held is " + plan.asOf() + ", not " + sessionDate
                    + "'s: the stop is from that session";
        }
        return new Suggestion(stock.profile(), stock.symbol(), stock.quantity(), stock.averageCost(), plan, problem);
    }

    /** The first trading day after {@code date}; a run of more than a fortnight without one means the calendar is wrong. */
    private LocalDate nextSession(LocalDate date) {
        LocalDate candidate = date.plusDays(1);
        for (int guard = 0; guard < 14 && !calendar.isTradingDay(candidate); guard++) {
            candidate = candidate.plusDays(1);
        }
        return candidate;
    }

    /**
     * The notification for one stop. Keyed by the account, stock, session and stop, so running the evening again tells
     * nothing twice, while a stop that has changed is told again.
     *
     * @param name the account's name to put in the title; null to leave it out (with one account)
     */
    public static Alert alert(Report report, Suggestion suggestion, String name, long firedAtEpoch) {
        StopLossPlanner.Plan plan = suggestion.plan();
        String forWhom = name == null ? "" : " · " + name;
        String key = String.join(":", RULE, String.valueOf(suggestion.account()), suggestion.symbol(),
                report.nextSession().toString(), plan == null ? "none" : String.format(Locale.ROOT, "%.2f", plan.stop()));
        if (plan == null) {
            return new Alert(report.sessionDate(), firedAtEpoch, suggestion.symbol(), RULE, AlertSeverity.NOTABLE,
                    "no stop for " + DAY.format(report.nextSession()) + forWhom, suggestion.problem(), key);
        }
        String title = String.format(Locale.ROOT, "stop %.2f for %s (%s)%s", plan.stop(),
                DAY.format(report.nextSession()), plan.basis().label(), forWhom);
        StringBuilder message = new StringBuilder(String.format(Locale.ROOT, "%.1f%% under the close %.2f",
                plan.pctUnderClose(), plan.close()));
        Double vsCost = plan.stopVsCostPct();
        if (vsCost != null) {
            message.append(String.format(Locale.ROOT, ", %s%.1f%% against your cost %.2f", vsCost >= 0 ? "+" : "",
                    vsCost, plan.averageCost()));
        }
        message.append(". ").append(capitalised(plan.why())).append('.');
        if (suggestion.problem() != null) {
            message.append(" Note: ").append(suggestion.problem()).append('.');
        }
        return new Alert(report.sessionDate(), firedAtEpoch, suggestion.symbol(), RULE, AlertSeverity.NOTABLE, title,
                message.toString(), key);
    }

    private static String capitalised(String text) {
        return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }
}
