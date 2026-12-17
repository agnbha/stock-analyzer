package com.stockanalyzer.watchlist;

import com.stockanalyzer.alert.AlertEngine;
import com.stockanalyzer.alert.AlertPolicy;
import com.stockanalyzer.canslim.DailyBar;
import com.stockanalyzer.client.CandleDataClient;
import com.stockanalyzer.intraday.TradingCalendar;
import com.stockanalyzer.model.Alert;
import com.stockanalyzer.model.Candle;
import com.stockanalyzer.model.Instrument;
import com.stockanalyzer.model.StockCandleSeries;
import com.stockanalyzer.store.AlertRepository;
import com.stockanalyzer.util.MarketClock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The Watchlist's gaps at the open, on invented prices: a day of 2026-03-10, the previous session 2026-03-09. */
class WatchlistGapAlertsTest {

    private static final MarketClock MARKET = MarketClock.nse();
    private static final LocalDate TODAY = LocalDate.of(2026, 3, 10);
    private static final LocalDate PREVIOUS = LocalDate.of(2026, 3, 9);
    private static final long OPEN = MARKET.sessionOpenEpoch(TODAY);

    private final MovableClock clock = new MovableClock(OPEN + 70);
    private final List<String> watched = new ArrayList<>(List.of("ACME"));
    /** Each stock's first minute's open today; absent: not traded yet. */
    private final Map<String, Double> opens = new HashMap<>();
    /** The stored daily bars; a stock missing here has its previous bar from the provider's daily candle. */
    private final Map<String, List<DailyBar>> stored = new HashMap<>();
    private final List<String> fetched = new ArrayList<>();
    private final List<java.time.LocalDateTime> starts = new ArrayList<>();
    private final List<Alert> log = new ArrayList<>();
    private final List<Alert> published = new ArrayList<>();
    private final AlertRepository repository = new AlertRepository() {
        @Override
        public boolean alreadyFired(String key) {
            return log.stream().anyMatch(alert -> alert.idempotencyKey().equals(key));
        }

        @Override
        public void logFired(Alert alert) {
            log.add(alert);
        }

        @Override
        public List<Alert> firedOn(LocalDate date) {
            return log;
        }
    };

    private final CandleDataClient candles = (symbol, exchange, segment, start, end, interval) -> {
        fetched.add(symbol + "/" + interval);
        starts.add(start);
        if (interval == 1440) {
            long day = MARKET.sessionOpenEpoch(PREVIOUS);
            return new StockCandleSeries(symbol, exchange, segment, List.of(new Candle(day, 52, 55, 50, 54, 1000)));
        }
        Double open = opens.get(symbol);
        List<Candle> minutes = open == null ? List.of()
                : List.of(new Candle(OPEN + 60, open + 1, open + 2, open, open + 1, 500),
                        new Candle(OPEN, open, open + 1, open - 1, open + 1, 900));
        return new StockCandleSeries(symbol, exchange, segment, minutes);
    };

    private final TradingCalendar calendar = new TradingCalendar() {
        @Override
        public boolean isTradingDay(LocalDate date) {
            return !date.equals(LocalDate.of(2026, 3, 11));
        }

        @Override
        public List<LocalDate> tradingDaysBetween(LocalDate from, LocalDate to) {
            return List.of();
        }

        @Override
        public LocalDate previousTradingDay(LocalDate date) {
            return date.minusDays(1);
        }
    };

    private WatchlistGapAlerts gaps() {
        stored.putIfAbsent("ACME", List.of(new DailyBar(PREVIOUS.minusDays(1), 90, 99, 89, 98, 1000),
                new DailyBar(PREVIOUS, 101, 110, 100, 105, 1000)));
        return new WatchlistGapAlerts(() -> List.copyOf(watched),
                symbol -> symbol.equals("NOSUCH") ? Optional.empty()
                        : Optional.of(new Instrument(symbol.hashCode(), symbol, "NSE", "CASH", symbol)),
                instrument -> stored.getOrDefault(instrument.symbol(), List.of()), candles,
                new AlertEngine(new AlertPolicy(repository), published::add, repository), calendar, MARKET, clock);
    }

    @Test
    @DisplayName("an open above the previous session's high is a gap up, sent once with how far it opened")
    void gapUp() {
        WatchlistGapAlerts gaps = gaps();
        opens.put("ACME", 112.0);

        List<Alert> sent = gaps.check();

        assertEquals(1, sent.size());
        Alert alert = sent.get(0);
        assertEquals("ACME gapped up", alert.title());
        assertEquals("Opened at 112.00, +6.67% on the previous close 105.00 and +1.82% beyond the previous high 110.00 "
                + "(2026-03-09).", alert.message());
        assertEquals("watchlist-gap:ACME:2026-03-10", alert.idempotencyKey());
        assertEquals("ACME", alert.symbol(), "the banner opens the stock's chart");
        assertEquals(TODAY.atTime(9, 0), starts.get(0),
                "asked from the pre-open, so the first candle opens at the auction's opening price");
        assertEquals(List.of(alert), published);

        clock.at(OPEN + 130);
        assertEquals(List.of(), gaps.check(), "settled: not looked at again today");
        assertEquals(1, fetched.size());
        assertEquals(List.of(), gaps().check(), "a daemon restarted mid-session does not send it again");
    }

    @Test
    @DisplayName("an open below the previous low is a gap down; one inside the range, even at the high, is none")
    void gapDownAndNone() {
        watched.add("BETA");
        watched.add("GAMMA");
        stored.put("BETA", List.of(new DailyBar(PREVIOUS, 101, 110, 100, 105, 1000)));
        stored.put("GAMMA", List.of(new DailyBar(PREVIOUS, 101, 110, 100, 105, 1000)));
        opens.put("ACME", 98.5);
        opens.put("BETA", 110.0);
        opens.put("GAMMA", 100.0);

        List<Alert> sent = gaps().check();

        assertEquals(1, sent.size());
        assertEquals("ACME gapped down", sent.get(0).title());
        assertTrue(sent.get(0).message().contains("-6.19% on the previous close 105.00 and -1.50% beyond the previous "
                + "low 100.00"), sent.get(0).message());
    }

    @Test
    @DisplayName("a stock not traded yet is tried each minute; one ticked during the session is checked at the next")
    void laterOpensAndLaterTicks() {
        WatchlistGapAlerts gaps = gaps();
        assertEquals(List.of(), gaps.check(), "no candle yet");

        opens.put("ACME", 95.0);
        watched.add("DELTA");
        stored.put("DELTA", List.of(new DailyBar(PREVIOUS, 101, 110, 100, 105, 1000)));
        opens.put("DELTA", 111.0);
        clock.at(OPEN + 130);

        assertEquals(List.of("ACME gapped down", "DELTA gapped up"),
                gaps.check().stream().map(Alert::title).toList());
    }

    @Test
    @DisplayName("without the previous session's bar stored, its daily candle comes from the provider")
    void previousBarFromTheProvider() {
        watched.set(0, "EPS");
        stored.put("EPS", List.of());
        opens.put("EPS", 56.0);

        List<Alert> sent = gaps().check();

        assertEquals(List.of("EPS/1", "EPS/1440"), fetched);
        assertEquals("EPS gapped up", sent.get(0).title());
        assertTrue(sent.get(0).message().contains("beyond the previous high 55.00"), sent.get(0).message());
    }

    @Test
    @DisplayName("nothing before a minute after the open, after the close, on a holiday, or for an unknown symbol")
    void quietTimes() {
        opens.put("ACME", 120.0);
        clock.at(OPEN + 30);
        assertEquals(List.of(), gaps().check(), "the first minute is not over");
        clock.at(MARKET.sessionCloseEpoch(TODAY) + 60);
        assertEquals(List.of(), gaps().check(), "after the close");
        clock.at(MARKET.sessionOpenEpoch(LocalDate.of(2026, 3, 11)) + 120);
        assertEquals(List.of(), gaps().check(), "a holiday");
        assertEquals(List.of(), fetched);

        clock.at(OPEN + 70);
        watched.set(0, "NOSUCH");
        assertEquals(List.of(), gaps().check());
        assertEquals(List.of(), fetched, "an unknown symbol is not fetched");
    }

    @Test
    @DisplayName("the Watchlist file: the stocks ticked, not the ones taken off; none without a file or a table")
    void watchlistFile(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("watchlist.db");
        assertEquals(List.of(), new WatchlistFile(file).symbols(), "no file");
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + file);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE other (x)");
        }
        assertEquals(List.of(), new WatchlistFile(file).symbols(), "no table: nothing ticked yet");
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + file);
             Statement statement = connection.createStatement()) {
            for (String sql : java.nio.file.Files.readString(Path.of("grafana", "watchlist.sql"))
                    .replaceAll("(?m)--.*$", "").split(";")) {
                if (!sql.isBlank()) {
                    statement.execute(sql);
                }
            }
            statement.execute("INSERT INTO watchlist VALUES ('ZETA', 1, 1, 1, 1), ('ACME', 1, 1, 1, 1), "
                    + "('BETA', 0, 1, 2, 2)");
        }
        assertEquals(List.of("ACME", "ZETA"), new WatchlistFile(file).symbols());
    }

    /** A clock set by the test. */
    private static final class MovableClock extends Clock {
        private long epochSeconds;

        MovableClock(long epochSeconds) {
            this.epochSeconds = epochSeconds;
        }

        void at(long seconds) {
            epochSeconds = seconds;
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochSecond(epochSeconds);
        }
    }
}
