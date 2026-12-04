package com.stockanalyzer.sector;

import com.stockanalyzer.canslim.MarketListing;
import com.stockanalyzer.sector.NseQuoteClient.Classification;
import com.stockanalyzer.store.Database;
import com.stockanalyzer.store.TestDatabase;
import com.stockanalyzer.store.jdbc.SqliteIndustryRepository;
import com.stockanalyzer.store.jdbc.SqliteInstrumentRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Asking NSE for each stock's industry, slowly, against a stand-in for NSE. The companies are made up. */
class IndustryRefreshTest {

    private static final long NOW = 1_796_000_000L;
    private static final long DAY = 86_400L;
    private static final IndustryRefresh.Pace PACE = new IndustryRefresh.Pace(Duration.ofMillis(1500),
            Duration.ofSeconds(60), 3);

    @TempDir
    Path directory;

    private Database database;
    private SqliteInstrumentRepository instruments;
    private SqliteIndustryRepository repository;
    private final List<String> asked = new ArrayList<>();
    private final List<Long> slept = new ArrayList<>();
    private final Map<String, Classification> nse = new HashMap<>();
    private final List<Boolean> refusals = new ArrayList<>();

    @BeforeEach
    void setUp() {
        database = TestDatabase.open(directory);
        instruments = new SqliteInstrumentRepository(database);
        repository = new SqliteIndustryRepository(database);
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    private static MarketListing nseListing(String symbol, String series) {
        return new MarketListing(symbol, "NSE", symbol + " Ltd", "INE000000000", series, symbol);
    }

    private IndustryRefresh refresh(List<MarketListing> listings) {
        return new IndustryRefresh(() -> listings, (symbol, series) -> {
            asked.add(symbol + "/" + series);
            if (!refusals.isEmpty() && refusals.removeFirst()) {
                throw new NseQuoteClient.RefusedException("NSE's quote data answered HTTP 403 for " + symbol, 403,
                        null);
            }
            return Optional.ofNullable(nse.get(symbol));
        }, instruments, repository, SectorCatalog.standard(), Clock.fixed(Instant.ofEpochSecond(NOW), ZoneOffset.UTC),
                PACE, slept::add);
    }

    private static Classification classified(String sector, String basic) {
        return new Classification("Macro", sector, "Industry", basic);
    }

    @Test
    @DisplayName("NSE's listings only, each under its own series, one at a time with a pause between; NSE's sector matched")
    void asksEachNseListing() {
        nse.put("BANKCO", classified("Financial Services", "Private Sector Bank"));
        nse.put("CHEMCO", classified("  chemicals ", "Specialty Chemicals"));
        nse.put("ODDCO", classified("Space", "Rockets"));
        List<MarketListing> listings = List.of(nseListing("CHEMCO", "BE"), nseListing("BANKCO", "EQ"),
                nseListing("ODDCO", "EQ"), nseListing("GONE", "BZ"),
                new MarketListing("BSEONLY", "BSE", "Bse Only Ltd", "INE000000001", "B", "500001"));

        IndustryRefresh.Result result = refresh(listings).refresh(25, 0);

        assertEquals(List.of("BANKCO/EQ", "CHEMCO/BE", "GONE/BZ", "ODDCO/EQ"), asked, "never asked: by symbol; no BSE");
        assertEquals(List.of(1500L, 1500L, 1500L), slept, "a pause between requests, none before the first");
        assertEquals(new IndustryRefresh.Result(4, 4, 3, 1, 0, false, Set.of("Space")), result);
        assertEquals(List.of("BANKCO IN0501 Private Sector Bank", "CHEMCO IN0101 Specialty Chemicals",
                "GONE null null", "ODDCO null Rockets"), stored(), "NSE's names kept; an unknown sector, no code");
    }

    @Test
    @DisplayName("only what is due: never asked, or asked the given number of days ago or more, the longest ago first")
    void onlyWhatIsDue() {
        long fresh = instruments.findOrCreate("FRESH", "NSE", "CASH");
        long old = instruments.findOrCreate("OLD", "NSE", "CASH");
        long older = instruments.findOrCreate("OLDER", "NSE", "CASH");
        repository.save(fresh, classified("Power", "Power Generation"), "IN1101", NOW - 10 * DAY);
        repository.save(old, classified("Power", "Power Generation"), "IN1101", NOW - 25 * DAY);
        repository.save(older, classified("Power", "Power Generation"), "IN1101", NOW - 40 * DAY);
        List<MarketListing> listings = List.of(nseListing("FRESH", "EQ"), nseListing("OLD", "EQ"),
                nseListing("OLDER", "EQ"), nseListing("NEW", "EQ"));

        IndustryRefresh.Result result = refresh(listings).refresh(25, 2);

        assertEquals(List.of("NEW/EQ", "OLDER/EQ"), asked, "never asked first, then the oldest; the limit stops at two");
        assertEquals(3, result.due());
        assertEquals(2, result.asked());
    }

    @Test
    @DisplayName("a refusal: a minute's pause, then the same stock again; three in a row and the run stops")
    void refusals() {
        nse.put("A", classified("Power", "Power Generation"));
        nse.put("B", classified("Power", "Power Generation"));
        refusals.addAll(List.of(false, true, false, true, true, true));
        List<MarketListing> listings = List.of(nseListing("A", "EQ"), nseListing("B", "EQ"), nseListing("C", "EQ"),
                nseListing("D", "EQ"));

        IndustryRefresh.Result result = refresh(listings).refresh(25, 0);

        assertEquals(List.of("A/EQ", "B/EQ", "B/EQ", "C/EQ", "C/EQ", "C/EQ"), asked);
        assertEquals(List.of(1500L, 60_000L, 1500L, 60_000L, 60_000L), slept);
        assertTrue(result.stopped(), "C refused three times in a row");
        assertEquals(2, result.asked());
        assertEquals(4, result.refused());
        assertEquals(List.of("A IN1101 Power Generation", "B IN1101 Power Generation"), stored(),
                "C and D are left for the next run");
        assertFalse(refresh(listings).refresh(25, 0).stopped(), "the next run picks up C and D");
        assertEquals(List.of("C/EQ", "D/EQ"), asked.subList(6, 8));
    }

    private List<String> stored() {
        return database.read(connection -> {
            List<String> rows = new ArrayList<>();
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery("SELECT i.symbol, n.sector_code, n.basic_industry "
                         + "FROM nse_industry n JOIN instrument i ON i.id = n.instrument_id ORDER BY i.symbol")) {
                while (rs.next()) {
                    rows.add(rs.getString(1) + " " + rs.getString(2) + " " + rs.getString(3));
                }
            }
            return rows;
        });
    }
}
