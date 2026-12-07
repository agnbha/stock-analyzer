package com.stockanalyzer.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.stockanalyzer.model.AccountSnapshot;
import com.stockanalyzer.model.Product;
import com.stockanalyzer.model.Side;
import com.stockanalyzer.model.Trade;
import com.stockanalyzer.store.jdbc.SqliteAccountBalanceRepository;
import com.stockanalyzer.store.jdbc.SqliteHeldStockRepository;
import com.stockanalyzer.store.jdbc.SqliteTradeRepository;
import com.stockanalyzer.util.JsonMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@code v_held_now}: what an account holds now, from Groww's latest holdings reading and the fills since, as the CAN
 * SLIM scan's sell rules, the market-day daemon and Candles and Calls' Symbol box read it. The accounts, stocks and
 * prices are invented.
 */
class HeldNowTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final LocalDate MONDAY = LocalDate.of(2026, 3, 2);
    private static final LocalDate TUESDAY = MONDAY.plusDays(1);
    private static final LocalDate WEDNESDAY = MONDAY.plusDays(2);

    @TempDir
    Path directory;

    private Database database;
    private final AtomicInteger fills = new AtomicInteger();

    @BeforeEach
    void setUp() {
        database = TestDatabase.open(directory);
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    @Test
    @DisplayName("the reading is what is held: a stock whose fills the journal never had is held, or not, as Groww says")
    void theReadingNotTheFills() {
        // Bought long before the journal began: no fills at all, yet held.
        reading("first", TUESDAY, holding("OLDBUY", 500, 200.0));
        // Bought in the journal and sold on a day nobody imported: the fills say held, the reading does not.
        trade("first", MONDAY.minusDays(30), "GONE", Side.BUY, 2000, 15.0, Product.CNC);

        assertEquals(List.of(new HeldStockRepository.HeldStock("first", "OLDBUY", 500, 200.0)), held("first"));
    }

    @Test
    @DisplayName("the reading leaves out its own day's trades, so they and any later ones are added to it, and not twice")
    void fillsFromTheReadingsDayOn() {
        reading("first", TUESDAY, holding("KEEP", 100, 50.0), holding("SOLD", 40, 80.0), holding("SOME", 10, 300.0));
        trade("first", MONDAY, "KEEP", Side.BUY, 100, 50.0, Product.CNC);      // already in the reading
        trade("first", TUESDAY, "NEW", Side.BUY, 70, 20.0, Product.CNC);       // bought the day of the reading
        trade("first", TUESDAY, "SOLD", Side.SELL, 40, 90.0, Product.CNC);     // sold that day, still in the reading
        trade("first", WEDNESDAY, "SOME", Side.SELL, 4, 310.0, Product.CNC);   // part sold since
        trade("first", WEDNESDAY, "KEEP", Side.BUY, 100, 60.0, Product.CNC);   // more bought since, at a new price

        assertEquals(List.of(
                new HeldStockRepository.HeldStock("first", "KEEP", 200, 55.0),
                new HeldStockRepository.HeldStock("first", "NEW", 70, 20.0),
                new HeldStockRepository.HeldStock("first", "SOME", 6, 300.0)), held("first"),
                "a sale leaves the average cost as it was");
    }

    @Test
    @DisplayName("an intraday buy counts while it is open; squared off, it is gone and leaves the cost of the delivery alone")
    void intraday() {
        reading("first", TUESDAY, holding("BOTH", 10, 100.0));
        trade("first", WEDNESDAY, "OPEN", Side.BUY, 50, 40.0, Product.MIS);
        trade("first", WEDNESDAY, "SHUT", Side.BUY, 50, 40.0, Product.MIS);
        trade("first", WEDNESDAY, "SHUT", Side.SELL, 50, 41.0, Product.MIS);
        trade("first", WEDNESDAY, "BOTH", Side.BUY, 20, 130.0, Product.MIS);
        trade("first", WEDNESDAY, "BOTH", Side.SELL, 20, 131.0, Product.MIS);

        assertEquals(List.of(
                new HeldStockRepository.HeldStock("first", "BOTH", 10, 100.0),
                new HeldStockRepository.HeldStock("first", "OPEN", 50, 40.0)), held("first"));
    }

    @Test
    @DisplayName("a reading with nothing in it means nothing is held: an older reading does not come back")
    void soldEverything() {
        reading("first", MONDAY, holding("THEN", 10, 100.0));
        reading("first", TUESDAY);

        assertEquals(List.of(), held("first"));
    }

    @Test
    @DisplayName("each account from its own reading and fills; the daemon's list takes every account")
    void accounts() {
        reading("first", TUESDAY, holding("SHARED", 10, 100.0), holding("MINE", 5, 10.0));
        reading("second", MONDAY, holding("SHARED", 3, 90.0));
        trade("second", TUESDAY, "THEIRS", Side.BUY, 8, 25.0, Product.CNC);
        trade("first", TUESDAY, "THEIRS", Side.SELL, 8, 26.0, Product.MIS);   // short intraday: not held

        assertEquals(List.of("MINE", "SHARED"), symbols(held("first")));
        assertEquals(List.of("SHARED", "THEIRS"), symbols(held("second")));
        assertEquals(List.of("MINE", "SHARED", "SHARED", "THEIRS"),
                symbols(SqliteHeldStockRepository.everyAccount(database).heldNow()));
    }

    @Test
    @DisplayName("Candles and Calls lists the stocks the accounts picked hold now, each once, and nothing else")
    void candlesAndCallsSymbolBox() throws IOException {
        reading("first", TUESDAY, holding("SHARED", 10, 100.0), holding("MINE", 5, 10.0));
        reading("second", TUESDAY, holding("SHARED", 3, 90.0), holding("THEIRS", 1, 1.0));
        trade("first", MONDAY.minusDays(60), "CONFIGURED", Side.BUY, 1, 1.0, Product.MIS);

        JsonNode variable = JsonMapper.INSTANCE.readTree(Files.readString(
                Path.of("grafana", "dashboards", "02-candles-and-calls.json"))).path("templating").path("list").get(0);
        assertEquals("symbol", variable.path("name").asText());
        String query = variable.path("query").asText();
        assertEquals(query, variable.path("definition").asText());

        assertEquals(List.of("MINE", "SHARED"), column(query.replace("${profile:sqlstring}", "'first'")));
        assertEquals(List.of("MINE", "SHARED", "THEIRS"),
                column(query.replace("${profile:sqlstring}", "'first','second'")));
        assertEquals(true, variable.path("current").isEmpty() || variable.path("current").path("value").asText().isEmpty(),
                "no stock pinned: the page opens on the first one held");
    }

    private static AccountSnapshot.Holding holding(String symbol, double quantity, double averagePrice) {
        return new AccountSnapshot.Holding(symbol, null, quantity, averagePrice, null);
    }

    private void reading(String profile, LocalDate day, AccountSnapshot.Holding... holdings) {
        new SqliteAccountBalanceRepository(database, profile).record(day,
                new AccountSnapshot(1_000, 0, 1_000, 0, List.of(holdings), 1L));
    }

    private void trade(String profile, LocalDate day, String symbol, Side side, int quantity, double price,
                       Product product) {
        int n = fills.incrementAndGet();
        long at = day.atTime(10, 0).atZone(IST).toEpochSecond() + n;
        new SqliteTradeRepository(database, profile).importAll(List.of(new Trade(0, symbol, "t-" + n, "o-" + n, day,
                at, side, quantity, price, product, 0, null, Trade.ChargesSource.MODELLED, Trade.TradeSource.BROKER,
                null)), "NSE", "CASH");
    }

    private List<HeldStockRepository.HeldStock> held(String profile) {
        return SqliteHeldStockRepository.of(database, profile).heldNow();
    }

    private static List<String> symbols(List<HeldStockRepository.HeldStock> held) {
        return held.stream().map(HeldStockRepository.HeldStock::symbol).toList();
    }

    private List<String> column(String sql) {
        return database.read(connection -> {
            List<String> values = new ArrayList<>();
            try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
                while (rs.next()) {
                    values.add(rs.getString(1));
                }
            }
            return values;
        });
    }
}
