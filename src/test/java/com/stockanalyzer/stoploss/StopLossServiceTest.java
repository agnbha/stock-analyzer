package com.stockanalyzer.stoploss;

import com.stockanalyzer.canslim.DailyBar;
import com.stockanalyzer.intraday.TradingCalendar;
import com.stockanalyzer.model.Alert;
import com.stockanalyzer.model.AlertSeverity;
import com.stockanalyzer.store.Database;
import com.stockanalyzer.store.HeldStockRepository;
import com.stockanalyzer.store.TestDatabase;
import com.stockanalyzer.store.jdbc.SqliteDailyBarRepository;
import com.stockanalyzer.store.jdbc.SqliteInstrumentRepository;
import com.stockanalyzer.util.MarketClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The stops for every account's held shares, from the daily bars in a real, migrated database. The accounts, stocks,
 * holdings and prices are made up.
 */
class StopLossServiceTest {

    private static final MarketClock MARKET = MarketClock.nse();
    /** A Friday; the Monday after is a holiday. */
    private static final LocalDate FRIDAY = LocalDate.of(2026, 3, 6);
    private static final LocalDate HOLIDAY = LocalDate.of(2026, 3, 9);

    @TempDir
    Path directory;

    private Database database;
    private SqliteInstrumentRepository instruments;
    private SqliteDailyBarRepository dailyBars;
    private final List<HeldStockRepository.HeldStock> held = new ArrayList<>();

    private final TradingCalendar calendar = new TradingCalendar() {
        @Override
        public boolean isTradingDay(LocalDate date) {
            return date.getDayOfWeek() != DayOfWeek.SATURDAY && date.getDayOfWeek() != DayOfWeek.SUNDAY
                    && !date.equals(HOLIDAY);
        }

        @Override
        public List<LocalDate> tradingDaysBetween(LocalDate from, LocalDate to) {
            throw new UnsupportedOperationException();
        }

        @Override
        public LocalDate previousTradingDay(LocalDate date) {
            throw new UnsupportedOperationException();
        }
    };

    @BeforeEach
    void setUp() {
        database = TestDatabase.open(directory);
        instruments = new SqliteInstrumentRepository(database);
        dailyBars = new SqliteDailyBarRepository(database);
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    private StopLossService service() {
        return new StopLossService(() -> List.copyOf(held), instruments, dailyBars, calendar,
                StopLossCriteria.defaults(), "CASH");
    }

    /** Eighty sessions at 100, ranging 99 to 101, the last on {@code last}. */
    private void flatBars(String symbol, String exchange, LocalDate last) {
        long id = instruments.findOrCreate(symbol, exchange, "CASH");
        List<DailyBar> bars = new ArrayList<>();
        for (int i = 79; i >= 0; i--) {
            bars.add(new DailyBar(last.minusDays(i), 100, 101, 99, 100, 1000));
        }
        dailyBars.upsert(id, bars, bar -> MARKET.sessionOpenEpoch(bar.date()));
    }

    @Test
    @DisplayName("every account's holdings get a stop for the next trading session, from the bars up to the session")
    void everyAccount() {
        flatBars("ALPHA", "NSE", FRIDAY.plusDays(3));
        flatBars("BETA", "BSE", FRIDAY);
        held.add(new HeldStockRepository.HeldStock("First", "ALPHA", 10, 90));
        held.add(new HeldStockRepository.HeldStock("Second", "BETA", 4, 0));

        StopLossService.Report report = service().suggest(FRIDAY);

        assertEquals(LocalDate.of(2026, 3, 10), report.nextSession(), "over the weekend and Monday's holiday");
        assertEquals(2, report.suggestions().size());
        StopLossService.Suggestion alpha = report.suggestions().getFirst();
        assertEquals("First", alpha.account());
        assertEquals(FRIDAY, alpha.plan().asOf(), "a bar after the session is not read");
        assertEquals(StopBasis.PROFIT_LOCK, alpha.plan().basis());
        assertEquals(95.00, alpha.plan().stop(), 1e-9);
        assertEquals(50, alpha.rupeesAtRisk(), 1e-9);
        assertNull(alpha.problem());
        StopLossService.Suggestion beta = report.suggestions().get(1);
        assertEquals(StopBasis.MAX_RISK, beta.plan().basis(), "a listing on BSE alone is found there");
        assertEquals(92.00, beta.plan().stop(), 1e-9);
    }

    @Test
    @DisplayName("a holding with no bars, or bars older than the session, is said to be so")
    void missingAndStaleBars() {
        flatBars("ALPHA", "NSE", FRIDAY.minusDays(1));
        held.add(new HeldStockRepository.HeldStock("First", "ALPHA", 10, 0));
        held.add(new HeldStockRepository.HeldStock("First", "GAMMA", 3, 50));

        List<StopLossService.Suggestion> suggestions = service().suggest(FRIDAY).suggestions();

        assertEquals("the latest bar held is 2026-03-05, not 2026-03-06's: the stop is from that session",
                suggestions.getFirst().problem());
        assertNull(suggestions.get(1).plan());
        assertEquals("no daily bars held, so no stop worked out", suggestions.get(1).problem());

        assertNull(service().suggest(LocalDate.of(2026, 3, 7)).suggestions().getFirst().problem(),
                "a day with no session has no bar of its own to wait for");
    }

    @Test
    @DisplayName("the notification gives the stop, its basis and the session; it is keyed so only a changed stop is told again")
    void notification() {
        flatBars("ALPHA", "NSE", FRIDAY);
        held.add(new HeldStockRepository.HeldStock("First", "ALPHA", 10, 90));
        StopLossService.Report report = service().suggest(FRIDAY);

        Alert alert = StopLossService.alert(report, report.suggestions().getFirst(), "First", 1_000L);

        assertEquals("ALPHA", alert.symbol());
        assertEquals(AlertSeverity.NOTABLE, alert.severity());
        assertEquals("stop 95.00 for Tue 10 Mar (part of the gain kept) · First", alert.title());
        assertEquals("5.0% under the close 100.00, +5.6% against your cost 90.00. Keeps 50% of the 11.1% gain over your "
                + "average cost 90.00 (the chart's own stop, the loss cap at 92.00, would give more of it back).",
                alert.message());
        assertEquals("stoploss.next.session:First:ALPHA:2026-03-10:95.00", alert.idempotencyKey());
        assertEquals("stop 95.00 for Tue 10 Mar (part of the gain kept)",
                StopLossService.alert(report, report.suggestions().getFirst(), null, 1_000L).title(),
                "with one account its name is left out");

        held.set(0, new HeldStockRepository.HeldStock("First", "ALPHA", 10, 97));
        assertNotEquals(alert.idempotencyKey(), StopLossService.alert(service().suggest(FRIDAY),
                service().suggest(FRIDAY).suggestions().getFirst(), "First", 1_000L).idempotencyKey());

        held.set(0, new HeldStockRepository.HeldStock("First", "DELTA", 1, 10));
        StopLossService.Report none = service().suggest(FRIDAY);
        Alert missing = StopLossService.alert(none, none.suggestions().getFirst(), null, 1_000L);
        assertEquals("no stop for Tue 10 Mar", missing.title());
        assertTrue(missing.message().startsWith("no daily bars held"), missing.message());
    }
}
