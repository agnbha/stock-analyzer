package com.stockanalyzer.review;

import com.fasterxml.jackson.databind.JsonNode;
import com.stockanalyzer.canslim.DailyBar;
import com.stockanalyzer.store.Database;
import com.stockanalyzer.store.TestDatabase;
import com.stockanalyzer.store.jdbc.SqliteDailyBarRepository;
import com.stockanalyzer.store.jdbc.SqliteInstrumentRepository;
import com.stockanalyzer.store.jdbc.SqliteTradeReviewRepository;
import com.stockanalyzer.util.JsonMapper;
import com.stockanalyzer.util.MarketClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Why each fill was taken, over a real, migrated database: the scans' runs before a fill and not after it, the Stage 2
 * EMAs of the session before, the stop suggested for its session and the cost of the lots a sell closed; then Account
 * Overview's queries over what it stores. The stocks, fills and prices are made up.
 */
class TradeReviewServiceTest {

    private static final MarketClock MARKET = MarketClock.nse();
    private static final Path DASHBOARDS = Path.of("grafana", "dashboards");

    @TempDir
    Path directory;

    private Database database;
    private SqliteInstrumentRepository instruments;
    private final List<LocalDate> days = new ArrayList<>();
    private LocalDate day;
    private LocalDate before;
    private final Map<String, Long> ids = new LinkedHashMap<>();
    private int trades;

    @BeforeEach
    void setUp() {
        database = TestDatabase.open(directory);
        instruments = new SqliteInstrumentRepository(database);
        for (LocalDate d = LocalDate.of(2026, 6, 1); days.size() < 62; d = d.plusDays(1)) {
            if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY) {
                days.add(d);
            }
        }
        before = days.get(59);
        day = days.get(60);
        // Flat closes for sixty sessions before the day, so every EMA is the close.
        for (String symbol : List.of("ALPHA", "BETA", "GAMMA", "DELTA", "EPSILON", "ZETA", "ETA")) {
            double close = switch (symbol) {
                case "BETA" -> 150;
                case "ZETA" -> 50;
                default -> 100;
            };
            flat(symbol, close, 60);
        }
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    private void flat(String symbol, double close, int sessions) {
        long id = instruments.findOrCreate(symbol, "NSE", "CASH");
        ids.put(symbol, id);
        List<DailyBar> bars = new ArrayList<>();
        for (int i = 0; i < sessions; i++) {
            bars.add(new DailyBar(days.get(i), close, close, close, close, 1000));
        }
        new SqliteDailyBarRepository(database).upsert(id, bars, bar -> MARKET.sessionOpenEpoch(bar.date()));
    }

    private long at(LocalDate d, int hour, int minute) {
        return MARKET.epochOf(d, LocalTime.of(hour, minute));
    }

    private void execute(String sql, Object... parameters) {
        database.inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                for (int i = 0; i < parameters.length; i++) {
                    statement.setObject(i + 1, parameters[i]);
                }
                statement.executeUpdate();
            }
        });
    }

    private long fill(String symbol, LocalDate d, String side, String product, int quantity, double price, String order) {
        trades++;
        execute("""
                INSERT INTO trade (instrument_id, broker_trade_id, order_id, session_date, executed_ts, side, quantity,
                                   price, product, charges_source, source, imported_at, profile)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'MODELLED', 'BROKER', 1, 'main')""",
                ids.get(symbol), "t" + trades, order, d.toString(), at(d, 10, trades % 50), side, quantity, price, product);
        return id("SELECT MAX(id) FROM trade");
    }

    private long id(String sql) {
        return database.read(connection -> {
            try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
                rs.next();
                return rs.getLong(1);
            }
        });
    }

    private void lot(String symbol, long buy, long sell, int quantity, double cost, double price) {
        double gross = (price - cost) * quantity;
        execute("""
                INSERT INTO realized_lot (instrument_id, buy_trade_id, sell_trade_id, product, quantity, buy_price,
                                          sell_price, opened_ts, closed_ts, holding_minutes, gross_pnl, charges_allocated,
                                          net_pnl, return_pct, profile)
                VALUES (?, ?, ?, 'CNC', ?, ?, ?, ?, ?, 1, ?, 10, ?, 0, 'main')""",
                ids.get(symbol), buy, sell, quantity, cost, price, at(days.get(30), 10, 0), at(day, 11, 0), gross,
                gross - 10);
    }

    private long canSlimRun(long runAt) {
        execute("INSERT INTO canslim_run (run_at, as_of, screened, evaluated, market_state) VALUES (?, ?, 0, 0, 'UPTREND')",
                runAt, before.toString());
        return id("SELECT MAX(id) FROM canslim_run");
    }

    private void canSlim(long run, String symbol, String signal, double pivot) {
        execute("""
                INSERT INTO canslim_score (run_id, instrument_id, source, letters, letters_passed, signal, pivot)
                VALUES (?, ?, 'MARKET', '', 0, ?, ?)""", run, ids.get(symbol), signal, pivot);
    }

    private List<Map<String, Object>> rows(String sql) {
        return database.read(connection -> {
            List<Map<String, Object>> rows = new ArrayList<>();
            try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
                ResultSetMetaData meta = rs.getMetaData();
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int i = 1; i <= meta.getColumnCount(); i++) {
                        row.put(meta.getColumnLabel(i), rs.getObject(i));
                    }
                    rows.add(row);
                }
            }
            return rows;
        });
    }

    private TradeReviewService service() {
        return new TradeReviewService(new SqliteTradeReviewRepository(database), new SqliteDailyBarRepository(database),
                new TradeReviewer(new TradeReviewer.Settings(5, 5, 5, 1, 3)),
                Clock.fixed(Instant.ofEpochSecond(1_800_000_000L), ZoneOffset.UTC));
    }

    /** The fills, each scan's run the evening before and one after, the stops and the lots. */
    private void history() {
        long beforeRun = canSlimRun(at(before, 16, 0));
        canSlim(beforeRun, "ALPHA", "WATCH_SETUP", 98);
        execute("INSERT INTO wedge_pop_run (run_at, as_of, scanned) VALUES (?, ?, 1)", at(before, 16, 30),
                before.toString());
        execute("""
                INSERT INTO wedge_pop_signal (run_id, instrument_id, signal, recent_pop, as_of, close, pivot, reason)
                VALUES ((SELECT MAX(id) FROM wedge_pop_run), ?, 'NEAR_PIVOT', 0, ?, 49, 50, 'near')""",
                ids.get("ZETA"), before.toString());
        execute("INSERT INTO stage2_run (run_at, as_of, ranked, members) VALUES (1, ?, 100, 1)", before.toString());
        execute("""
                INSERT INTO stage2_stock (run_id, instrument_id, as_of, signal, close, low, ema10, ema20, ema50, pivot_ema,
                                          pivot, mdt, mdt30, mdt_rank, mdt30_rank)
                VALUES ((SELECT MAX(id) FROM stage2_run), ?, ?, 'IN_STAGE2', 112, 111, 110, 105, 100, 10, 110, 1.2, 1.1,
                        5, 6)""", ids.get("EPSILON"), before.toString());
        execute("""
                INSERT INTO stop_suggestion (profile, symbol, session_date, next_session, quantity, close, stop,
                                             trigger_price, limit_price, basis, computed_at)
                VALUES ('main', 'BETA', ?, ?, 4, 200, 195, 195, 194, 'swing low', 1)""", before.toString(), day.toString());
        // After the fills: a CAN SLIM run that would read ALPHA as extended, which the fills could not have seen.
        long afterRun = canSlimRun(at(day, 16, 0));
        canSlim(afterRun, "ALPHA", "EXTENDED", 80);

        fill("ALPHA", day, "BUY", "CNC", 5, 100.5, "oa");
        fill("ALPHA", day, "BUY", "CNC", 5, 101.5, "oa");
        long betaBuy = fill("BETA", days.get(30), "BUY", "CNC", 4, 210, "ob1");
        long betaSell = fill("BETA", day, "SELL", "CNC", 4, 195.5, "ob2");
        lot("BETA", betaBuy, betaSell, 4, 210, 195.5);
        long gammaBuy = fill("GAMMA", days.get(30), "BUY", "CNC", 10, 100, "og1");
        long gammaSell = fill("GAMMA", day, "SELL", "CNC", 10, 120, "og2");
        lot("GAMMA", gammaBuy, gammaSell, 10, 100, 120);
        fill("DELTA", day, "BUY", "MIS", 50, 100, "od");
        fill("EPSILON", day, "BUY", "CNC", 3, 105.5, "oe");
        fill("ZETA", day, "BUY", "CNC", 20, 48.5, "oz");
        fill("ETA", day, "SELL", "CNC", 7, 99.6, "oh");
    }

    @Test
    @DisplayName("every fill reviewed against what came before it: the runs before, not after; Stage 2's EMAs; the "
            + "stop for its session; the lots' cost")
    void review() {
        history();
        TradeReviewService.Summary summary = service().review();
        assertEquals(10, summary.reviewed());

        Map<String, String> why = new LinkedHashMap<>();
        rows("""
                SELECT i.symbol || ' ' || t.side || ' ' || t.price AS fill, r.code || ': ' || r.reason AS why
                FROM trade t JOIN instrument i ON i.id = t.instrument_id JOIN trade_review r ON r.trade_id = t.id
                WHERE t.session_date = '%s' ORDER BY t.id""".formatted(day))
                .forEach(r -> why.put((String) r.get("fill"), (String) r.get("why")));
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("ALPHA BUY 100.5", "BUY_RANGE: In CAN SLIM's buy range");
        expected.put("ALPHA BUY 101.5", "BUY_RANGE: In CAN SLIM's buy range");
        expected.put("BETA SELL 195.5", "AT_STOP: At the suggested stop");
        expected.put("GAMMA SELL 120.0", "PROFIT_TAKEN: Profit taken");
        expected.put("DELTA BUY 100.0", "INTRADAY: Intraday (MIS)");
        expected.put("EPSILON BUY 105.5", "PULLBACK: Stage 2 pullback to EMA 20");
        expected.put("ZETA BUY 48.5", "NEAR_PIVOT: Near Wedge Pop's pivot");
        expected.put("ETA SELL 99.6", "AT_EMA50: Under EMA 50");
        assertEquals(expected, why, "ALPHA against the run of the evening before (pivot 98), not the one after (80)");

        Map<String, Object> beta = rows("""
                SELECT r.* FROM trade_review r JOIN trade t ON t.id = r.trade_id
                WHERE t.side = 'SELL' AND t.instrument_id = %d""".formatted(ids.get("BETA"))).getFirst();
        assertEquals(195.0, ((Number) beta.get("level")).doubleValue());
        assertEquals(210.0, ((Number) beta.get("cost")).doubleValue(), "the lot's cost");
        assertTrue(((String) beta.get("detail")).contains("a 6.9% loss"), (String) beta.get("detail"));
        assertEquals(1_800_000_000L, ((Number) beta.get("computed_at")).longValue());

        assertEquals(10, service().review().reviewed(), "run again, the same reviews replace the last");
        assertEquals(10L, ((Number) rows("SELECT COUNT(*) AS n FROM trade_review").getFirst().get("n")).longValue());
    }

    // ---- Account Overview -----------------------------------------------------------------------------------------

    private static JsonNode panel(int id) throws IOException {
        JsonNode root = JsonMapper.INSTANCE.readTree(Files.readString(DASHBOARDS.resolve("01-overview.json")));
        return StreamSupport.stream(root.path("panels").spliterator(), false)
                .filter(p -> p.path("id").asInt() == id).findFirst().orElseThrow();
    }

    private String sql(int id, String product) throws IOException {
        String sql = panel(id).path("targets").get(0).path("rawQueryText").asText()
                .replace("${profile:sqlstring}", "'main'").replace("${product}", product)
                .replace("$__from/1000", String.valueOf(at(days.get(0), 9, 15)))
                .replace("$__to/1000", String.valueOf(at(days.get(61), 15, 30)));
        assertFalse(sql.contains("$"), sql);
        return sql;
    }

    @Test
    @DisplayName("Account Overview's trades: an order a row at its fills' average price, with its reason, and a sell's "
            + "gross gain on the lots it closed")
    void tradesTable() throws IOException {
        history();
        service().review();
        List<Map<String, Object>> all = rows(sql(24, "ALL"));
        assertEquals(9, all.size(), "ten fills, ALPHA's two one order: " + all);
        Map<String, Object> alpha = all.stream().filter(r -> r.get("Symbol").equals("ALPHA")).findFirst().orElseThrow();
        assertEquals(10, ((Number) alpha.get("Qty")).intValue());
        assertEquals(101.0, ((Number) alpha.get("Price")).doubleValue(), 1e-9);
        assertEquals(2, ((Number) alpha.get("Fills")).intValue());
        assertEquals("In CAN SLIM's buy range", alpha.get("Why"));
        assertEquals(2.6, ((Number) alpha.get("vs level %")).doubleValue(), "the first fill's: 100.5 against 98");
        Map<String, Object> beta = all.stream()
                .filter(r -> r.get("Symbol").equals("BETA") && r.get("Side").equals("SELL")).findFirst().orElseThrow();
        assertEquals(-58.0, ((Number) beta.get("Realized P&L")).doubleValue(), 1e-9);
        assertEquals(-6.9, ((Number) beta.get("Return %")).doubleValue(), 1e-9);
        assertEquals("ETA", all.getFirst().get("Symbol"), "newest first");
        assertTrue(rows(sql(24, "CNC")).stream().noneMatch(r -> r.get("Symbol").equals("DELTA")), "delivery only");
        assertEquals(List.of("DELTA"), rows(sql(24, "MIS")).stream().map(r -> r.get("Symbol")).toList());
    }

    @Test
    @DisplayName("Account Overview's realized gains and losses by month, on the lots closed in each")
    void byMonth() throws IOException {
        history();
        List<Map<String, Object>> months = rows(sql(27, "ALL"));
        assertEquals(1, months.size());
        Map<String, Object> m = months.getFirst();
        assertEquals(day.toString().substring(0, 7), m.get("Month"));
        assertEquals(2, ((Number) m.get("Lots closed")).intValue());
        assertEquals(1, ((Number) m.get("Won")).intValue());
        assertEquals(1, ((Number) m.get("Lost")).intValue());
        assertEquals(142.0, ((Number) m.get("Gross P&L")).doubleValue(), 1e-9, "GAMMA's 200 and BETA's -58");
        assertEquals(122.0, ((Number) m.get("Net P&L")).doubleValue(), 1e-9);
        assertEquals(Map.of("Month", m.get("Month"), "Gross P&L", 142.0, "Net P&L", 122.0),
                Map.copyOf(rows(sql(26, "ALL")).getFirst()));
        assertTrue(rows(sql(27, "MIS")).isEmpty(), "no intraday lots closed");
    }

    @Test
    @DisplayName("Account Overview's holdings: add more today? Yes at a buy point, Wait near one, No under the cost or "
            + "extended")
    void addMoreToday() throws IOException {
        LocalDate reading = days.get(61);
        for (String symbol : List.of("HOLDYES", "HOLDUNDER", "HOLDWAIT", "HOLDEXT")) {
            flat(symbol, 1, 0);
        }
        bar("HOLDYES", reading, 103);
        bar("HOLDUNDER", reading, 95);
        bar("HOLDWAIT", reading, 102);
        bar("HOLDEXT", reading, 100);
        execute("INSERT INTO account_balance (profile, session_date, cash, source, recorded_at) VALUES ('main', ?, 1, "
                + "'broker', 1)", reading.toString());
        holding(reading, "HOLDYES", 100);
        holding(reading, "HOLDUNDER", 100);
        holding(reading, "HOLDWAIT", 90);
        holding(reading, "HOLDEXT", 90);
        long run = canSlimRun(at(reading, 16, 0));
        canSlim(run, "HOLDYES", "BUY_ZONE", 100);
        canSlim(run, "HOLDEXT", "EXTENDED", 80);
        execute("INSERT INTO stage2_run (run_at, as_of, ranked, members) VALUES (1, ?, 100, 1)", reading.toString());
        execute("""
                INSERT INTO stage2_stock (run_id, instrument_id, as_of, signal, close, low, ema10, ema20, ema50, pivot_ema,
                                          pivot, mdt, mdt30, mdt_rank, mdt30_rank)
                VALUES ((SELECT MAX(id) FROM stage2_run), ?, ?, 'NEAR_EMA10', 102, 101, 100, 95, 90, 10, 100, 1.2, 1.1,
                        5, 6)""", ids.get("HOLDWAIT"), reading.toString());
        execute("INSERT INTO stock_ema (instrument_id, as_of, close, ema10, ema20, ema50) VALUES (?, ?, 102, 100, 95, 90)",
                ids.get("HOLDWAIT"), reading.toString());

        Map<String, String> answers = new LinkedHashMap<>();
        rows(sql(25, "ALL")).forEach(r -> answers.put((String) r.get("Symbol"), r.get("Add more today?") + ": " + r.get("Why")));
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("HOLDYES", "Yes: In CAN SLIM's buy range: 3.0% over its pivot");
        expected.put("HOLDWAIT", "Wait: In Stage 2, 2.0% over EMA 10: add on a pullback to it");
        expected.put("HOLDEXT", "No: Extended: 25.0% past CAN SLIM's pivot");
        expected.put("HOLDUNDER", "No: Under your cost by 5.0%: adding would average down");
        assertEquals(expected, answers, "Yes first, then Wait, then the rest by value");
        assertEquals(new ArrayList<>(expected.keySet()), new ArrayList<>(answers.keySet()));
    }

    private void bar(String symbol, LocalDate d, double close) {
        new SqliteDailyBarRepository(database).upsert(ids.get(symbol),
                List.of(new DailyBar(d, close, close, close, close, 1000)), b -> MARKET.sessionOpenEpoch(b.date()));
    }

    private void holding(LocalDate d, String symbol, double cost) {
        execute("""
                INSERT INTO account_holding (profile, session_date, symbol, quantity, average_price, market_value,
                                             recorded_at)
                VALUES ('main', ?, ?, 10, ?, 0, 1)""", d.toString(), symbol, cost);
    }
}
