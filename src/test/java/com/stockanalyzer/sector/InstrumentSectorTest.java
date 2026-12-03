package com.stockanalyzer.sector;

import com.stockanalyzer.canslim.CompanyProfile;
import com.stockanalyzer.store.Database;
import com.stockanalyzer.store.SchemaMigrator;
import com.stockanalyzer.store.TestDatabase;
import com.stockanalyzer.store.jdbc.SqliteCompanyProfileRepository;
import com.stockanalyzer.store.jdbc.SqliteInstrumentRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The sector each instrument is in, from the classification on its company page. The companies are made up. */
class InstrumentSectorTest {

    @TempDir
    Path directory;

    private Database database;
    private SqliteInstrumentRepository instruments;
    private SqliteCompanyProfileRepository profiles;

    @BeforeEach
    void setUp() {
        database = TestDatabase.open(directory);
        instruments = new SqliteInstrumentRepository(database);
        profiles = new SqliteCompanyProfileRepository(database);
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    private static CompanyProfile classified(String classification) {
        return new CompanyProfile(null, classification, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, List.of(), List.of(), List.of(), List.of());
    }

    private void save(String symbol, String classification) {
        profiles.save(instruments.findOrCreate(symbol, "NSE", "CASH"), classified(classification), 1_000);
    }

    @Test
    @DisplayName("the sector holding the last industry named, whether the page names four levels, two or one")
    void fromTheClassification() {
        save("OLDPAGE", "Commodities › Chemicals › Chemicals & Petrochemicals › Specialty Chemicals");
        save("NEWPAGE", "Financial Services › Private Sector Bank");
        save("ONENAME", "Software Products");
        save("NOVEL", "Space Tourism");
        profiles.saveEmpty(instruments.findOrCreate("BLANK", "NSE", "CASH"), 1_000);
        instruments.findOrCreate("UNREAD", "BSE", "CASH");

        assertEquals(Map.of("OLDPAGE", "Chemicals", "NEWPAGE", "Financial Services",
                "ONENAME", "Information Technology", "NOVEL", "Unclassified", "BLANK", "Unclassified",
                "UNREAD", "Unclassified"), sectors(), "every instrument has a row; one with no known industry is "
                + "Unclassified");
    }

    @Test
    @DisplayName("NSE's sector first; screener.in's when NSE has none for the company or names none of the 22")
    void nseFirst() {
        save("BOTH", "Specialty Chemicals");
        save("NSENONE", "Specialty Chemicals");
        save("NSEODD", "Specialty Chemicals");
        com.stockanalyzer.store.jdbc.SqliteIndustryRepository nse =
                new com.stockanalyzer.store.jdbc.SqliteIndustryRepository(database);
        nse.save(instruments.findOrCreate("BOTH", "NSE", "CASH"),
                new NseQuoteClient.Classification("Commodities", "Fast Moving Consumer Goods", "Food Products",
                        "Packaged Foods"), "IN0401", 1_000);
        nse.save(instruments.findOrCreate("NSEONLY", "NSE", "CASH"),
                new NseQuoteClient.Classification("Energy", "Power", "Power", "Power Generation"), "IN1101", 1_000);
        nse.save(instruments.findOrCreate("NSENONE", "NSE", "CASH"), null, null, 1_000);
        nse.save(instruments.findOrCreate("NSEODD", "NSE", "CASH"),
                new NseQuoteClient.Classification("Macro", "Space", "Industry", "Rockets"), null, 1_000);

        assertEquals(Map.of("BOTH", "Fast Moving Consumer Goods", "NSEONLY", "Power", "NSENONE", "Chemicals",
                "NSEODD", "Chemicals"), sectors());
    }

    @Test
    @DisplayName("a page read again with another classification moves the company to that sector")
    void reread() {
        save("MOVER", "Specialty Chemicals");
        save("MOVER", "Power › Integrated Power Utilities");

        assertEquals(Map.of("MOVER", "Power"), sectors());
    }

    @Test
    @DisplayName("the migration files the profiles already held, as the sweep reads them from then on")
    void migrationFillsTheProfilesHeld() throws Exception {
        // A database as it was before the sectors came (schema v33), holding three profiles.
        Database before = Database.open("jdbc:sqlite:" + directory.resolve("before.db"), 5000);
        try {
            new SchemaMigrator(before).migrateTo(33);
            SqliteInstrumentRepository held = new SqliteInstrumentRepository(before);
            Map<String, String> pages = Map.of(
                    "OLDPAGE", "Commodities \u203a Chemicals \u203a Chemicals & Petrochemicals \u203a Specialty Chemicals",
                    "NEWPAGE", "Financial Services \u203a Private Sector Bank",
                    "NOVEL", "Space Tourism");
            for (Map.Entry<String, String> page : pages.entrySet()) {
                long id = held.findOrCreate(page.getKey(), "NSE", "CASH");
                before.inTransaction(connection -> {
                    try (java.sql.PreparedStatement insert = connection.prepareStatement(
                            "INSERT INTO company_profile (instrument_id, fetched_at, classification) VALUES (?, 1000, ?)")) {
                        insert.setLong(1, id);
                        insert.setString(2, page.getValue());
                        insert.executeUpdate();
                    }
                });
            }

            new SchemaMigrator(before).migrate();

            assertEquals(Map.of("OLDPAGE", "Chemicals", "NEWPAGE", "Financial Services", "NOVEL", "Unclassified"),
                    sectors(before));
            assertEquals(22, (int) before.read(connection -> {
                try (Statement statement = connection.createStatement();
                     ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM sector")) {
                    return rs.next() ? rs.getInt(1) : 0;
                }
            }));
        } finally {
            before.close();
        }
    }

    @Test
    @DisplayName("a migration merged after a newer one still runs: every version not yet applied is applied")
    void migrationsOutOfOrder() throws Exception {
        Database merged = Database.open("jdbc:sqlite:" + directory.resolve("merged.db"), 5000);
        try {
            new SchemaMigrator(merged).migrate();
            // As if v35's branch had been merged after a newer one: newer versions applied, v35 not.
            merged.inTransaction(connection -> {
                try (Statement statement = connection.createStatement()) {
                    statement.execute("DROP TABLE market_session");
                    statement.execute("DELETE FROM schema_migration WHERE version = 35");
                }
            });

            new SchemaMigrator(merged).migrate();

            assertEquals(0, (int) merged.read(connection -> {
                try (Statement statement = connection.createStatement();
                     ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM market_session")) {
                    return rs.next() ? rs.getInt(1) : -1;
                }
            }), "the table is back");
        } finally {
            merged.close();
        }
    }

    private Map<String, String> sectors() {
        return sectors(database);
    }

    private static Map<String, String> sectors(Database database) {
        return database.read(connection -> {
            Map<String, String> rows = new LinkedHashMap<>();
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery("SELECT symbol, sector FROM v_instrument_sector ORDER BY symbol")) {
                while (rs.next()) {
                    rows.put(rs.getString(1), rs.getString(2));
                }
            }
            return rows;
        });
    }
}
