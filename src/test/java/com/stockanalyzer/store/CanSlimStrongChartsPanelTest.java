package com.stockanalyzer.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.stockanalyzer.canslim.CanSlimScore;
import com.stockanalyzer.canslim.CanSlimSignal;
import com.stockanalyzer.canslim.MarketAssessment;
import com.stockanalyzer.canslim.MarketState;
import com.stockanalyzer.canslim.CompanyProfile;
import com.stockanalyzer.canslim.PriceAction;
import com.stockanalyzer.sector.SectorCatalog;
import com.stockanalyzer.store.jdbc.SqliteCanSlimRepository;
import com.stockanalyzer.store.jdbc.SqliteCompanyProfileRepository;
import com.stockanalyzer.store.jdbc.SqliteInstrumentRepository;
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
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * "Strong charts the buy rules do not flag" on the CAN SLIM page, by running its own query over scores saved the way
 * the scan saves them: which stocks it lists, what it calls each one, and the pivot it shows for a stock that cleared one
 * without the volume. The stocks and figures are invented.
 */
class CanSlimStrongChartsPanelTest {

    private static final Path DASHBOARD = Path.of("grafana", "dashboards", "06-canslim.json");
    private static final LocalDate AS_OF = LocalDate.of(2026, 11, 3);
    /** The Sector box on All: Grafana sends every sector it lists, Unclassified too. */
    private static final List<String> ALL_SECTORS = Stream.concat(
            SectorCatalog.standard().sectors().stream().map(SectorCatalog.Sector::name),
            Stream.of("Unclassified")).toList();

    @TempDir
    Path directory;

    private Database database;
    private SqliteInstrumentRepository instruments;
    private final Map<Long, CanSlimScore> scores = new LinkedHashMap<>();

    @BeforeEach
    void setUp() {
        database = TestDatabase.open(directory);
        instruments = new SqliteInstrumentRepository(database);
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    private static PriceAction action(double close, PriceAction.Base base, PriceAction.Breakout breakout,
                                      PriceAction.ClearedPivot cleared) {
        return new PriceAction(AS_OF, 300, close, close, null, null, null, 1.2, null, close, 1.0, 1.5, null, null, null,
                base, breakout, cleared, null, false);
    }

    /** One scored stock; {@code letters} is C, A and L only, the rest passing, so the rows differ by what is tested. */
    private void score(String symbol, boolean c, boolean a, int rs, CanSlimSignal signal, PriceAction action) {
        long id = instruments.findOrCreate(symbol, "NSE", "CASH");
        CanSlimScore.Letters letters = new CanSlimScore.Letters(c, a, true, true, rs >= 80, true, true);
        scores.put(id, new CanSlimScore(symbol, CanSlimScore.Source.MARKET, letters, 30.0, 25.0, 22.0, 9.0, 0.5, rs,
                action, null, signal, "reason for " + symbol, Map.of()));
    }

    private void save() {
        MarketAssessment market = new MarketAssessment("IDX", AS_OF, MarketState.CONFIRMED_UPTREND, 100.0, 95.0, null, 0,
                "test");
        new SqliteCanSlimRepository(database).saveRun(1_794_000_000L, "q", scores.size(), market, scores);
    }

    private static PriceAction.Base base(double pivot, double pctFromPivot) {
        return new PriceAction.Base(AS_OF.minusDays(60), pivot, 40, 12.0, 30.0, pctFromPivot,
                PriceAction.Pattern.FLAT_BASE, AS_OF.minusDays(60), pivot);
    }

    @Test
    @DisplayName("a pivot cleared on light volume is listed with the pivot it cleared, whatever the earnings")
    void clearedPivotIsListed() throws IOException {
        // No base of its own any more: the pivot columns of the score are empty, the cleared pivot is what is left.
        score("CLEARED", true, false, 94, CanSlimSignal.NONE,
                action(105.0, null, null, new PriceAction.ClearedPivot(AS_OF.minusDays(1), 100.0, 1.1, 1, 5.0)));
        score("SOUND", true, true, 90, CanSlimSignal.NONE,
                action(210.0, null, null, new PriceAction.ClearedPivot(AS_OF.minusDays(2), 200.0, 0.9, 2, 5.0)));
        save();

        List<Map<String, Object>> rows = rows();

        assertEquals(List.of("CLEARED", "SOUND"), column(rows, "Symbol"), "strongest relative strength first");
        Map<String, Object> cleared = rows.get(0);
        assertEquals("Cleared pivot, light volume", cleared.get("Chart"));
        assertEquals(100.0, ((Number) cleared.get("Pivot")).doubleValue(), 1e-9);
        assertEquals(5.0, ((Number) cleared.get("vs pivot %")).doubleValue(), 1e-9);
        assertEquals(AS_OF.minusDays(1).toString(), cleared.get("Cleared on"));
        assertEquals(1.1, ((Number) cleared.get("Volume that day")).doubleValue(), 1e-9);
        assertEquals("C-NSLIM", cleared.get("CAN SLIM"), "the letters are shown, so a failed A can be read off");
    }

    @Test
    @DisplayName("a stock near its pivot whose earnings fall short is listed, under what the chart shows")
    void nearPivotWithEarningsShort() throws IOException {
        score("NEAR", true, false, 88, CanSlimSignal.NONE, action(196.0, base(200.0, -2.0), null, null));
        score("BROKE", true, false, 86, CanSlimSignal.NONE, action(309.0, null,
                new PriceAction.Breakout(AS_OF.minusDays(3), 300.0, 2.0, 3, 3.0, 4.0, PriceAction.Pattern.BASE), null));
        save();

        List<Map<String, Object>> rows = rows();

        assertEquals(List.of("NEAR", "BROKE"), column(rows, "Symbol"));
        assertEquals("Near pivot", rows.get(0).get("Chart"));
        assertEquals(-2.0, ((Number) rows.get(0).get("vs pivot %")).doubleValue(), 1e-9);
        assertEquals("Broke out", rows.get(1).get("Chart"));
        assertEquals("", rows.get(1).get("Cleared on"), "text columns are never null: a null first row breaks the table");
    }

    @Test
    @DisplayName("not listed: weak relative strength, a failed C, a pivot too far off, or a signal the buy list already shows")
    void leftOut() throws IOException {
        score("WEAKRS", true, false, 70, CanSlimSignal.NONE, action(196.0, base(200.0, -2.0), null, null));
        score("NOQTR", false, false, 95, CanSlimSignal.NONE, action(196.0, base(200.0, -2.0), null, null));
        score("FAR", true, false, 92, CanSlimSignal.NONE, action(180.0, base(200.0, -10.0), null, null));
        score("NOBASE", true, false, 91, CanSlimSignal.NONE, action(180.0, null, null, null));
        score("WATCHED", true, true, 89, CanSlimSignal.WATCH_SETUP, action(196.0, base(200.0, -2.0), null, null));
        score("LISTED", true, false, 83, CanSlimSignal.NONE, action(196.0, base(200.0, -2.0), null, null));
        save();

        assertEquals(List.of("LISTED"), column(rows(), "Symbol"));
    }

    @Test
    @DisplayName("the new columns are on the latest scan's view, and a stock with none has them empty")
    void columnsOnTheView() {
        score("PLAIN", true, true, 90, CanSlimSignal.NONE, action(100.0, null, null, null));
        save();

        Boolean allEmpty = database.read(connection -> {
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery(
                         "SELECT cleared_pivot, cleared_date, cleared_volume_ratio FROM v_canslim_latest WHERE symbol = 'PLAIN'")) {
                return rs.next() && rs.getObject(1) == null && rs.getObject(2) == null && rs.getObject(3) == null;
            }
        });
        assertTrue(allEmpty);
    }

    @Test
    @DisplayName("the sectors picked narrow the list, and each stock is shown with its sector")
    void bySector() throws IOException {
        score("CHEMCO", true, false, 92, CanSlimSignal.NONE, action(196.0, base(200.0, -2.0), null, null));
        score("BANKCO", true, false, 90, CanSlimSignal.NONE, action(196.0, base(200.0, -2.0), null, null));
        score("UNREAD", true, false, 88, CanSlimSignal.NONE, action(196.0, base(200.0, -2.0), null, null));
        save();
        classify("CHEMCO", "Chemicals \u203a Specialty Chemicals");
        classify("BANKCO", "Financial Services \u203a Private Sector Bank");

        List<Map<String, Object>> all = rows(ALL_SECTORS);
        assertEquals(List.of("CHEMCO", "BANKCO", "UNREAD"), column(all, "Symbol"));
        assertEquals(List.of("Chemicals", "Financial Services", "Unclassified"), column(all, "Sector"),
                "a company whose page is not read yet is Unclassified, never blank");
        assertEquals(List.of("BANKCO"), column(rows(List.of("Financial Services")), "Symbol"));
        assertEquals(List.of("CHEMCO", "UNREAD"), column(rows(List.of("Chemicals", "Unclassified")), "Symbol"));
    }

    private void classify(String symbol, String classification) {
        new SqliteCompanyProfileRepository(database).save(instruments.findOrCreate(symbol, "NSE", "CASH"),
                new CompanyProfile(null, classification, null, null, null, null, null, null, null, null, null, null,
                        null, null, null, null, null, null, null, null, List.of(), List.of(), List.of(), List.of()),
                1_000);
    }

    private static JsonNode panel() throws IOException {
        for (JsonNode panel : JsonMapper.INSTANCE.readTree(Files.readString(DASHBOARD)).path("panels")) {
            if (panel.path("id").asInt() == 12) {
                return panel;
            }
        }
        throw new AssertionError("no panel 12");
    }

    private static List<Object> column(List<Map<String, Object>> rows, String name) {
        return rows.stream().map(row -> row.get(name)).toList();
    }

    private List<Map<String, Object>> rows() throws IOException {
        return rows(ALL_SECTORS);
    }

    /** The panel's rows with the Sector box on the sectors given, as Grafana writes them into the query. */
    private List<Map<String, Object>> rows(List<String> sectors) throws IOException {
        String picked = sectors.stream().map(name -> "'" + name.replace("'", "''") + "'")
                .collect(Collectors.joining(","));
        String query = panel().path("targets").get(0).path("queryText").asText()
                .replace("${sector:sqlstring}", picked)
                .replace("${watched:sqlstring}", "'-'");
        return database.read(connection -> {
            List<Map<String, Object>> rows = new ArrayList<>();
            try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(query)) {
                ResultSetMetaData columns = rs.getMetaData();
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int c = 1; c <= columns.getColumnCount(); c++) {
                        row.put(columns.getColumnLabel(c), rs.getObject(c));
                    }
                    rows.add(row);
                }
            }
            return rows;
        });
    }
}
