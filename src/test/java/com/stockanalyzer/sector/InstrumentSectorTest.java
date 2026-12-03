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
    @DisplayName("a page read again with another classification moves the company to that sector")
    void reread() {
        save("MOVER", "Specialty Chemicals");
        save("MOVER", "Power › Integrated Power Utilities");

        assertEquals(Map.of("MOVER", "Power"), sectors());
    }

    @Test
    @DisplayName("the migration files the profiles already held, as the sweep reads them from then on")
    void migrationFillsTheProfilesHeld() {
        save("OLDPAGE", "Commodities › Chemicals › Chemicals & Petrochemicals › Specialty Chemicals");
        save("NEWPAGE", "Financial Services › Private Sector Bank");
        save("NOVEL", "Space Tourism");
        // Back to the database as it was before the sectors came: the profiles held, no sector anywhere.
        database.inTransaction(connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.execute("DROP VIEW v_instrument_sector");
                statement.execute("ALTER TABLE company_profile DROP COLUMN sector_code");
                statement.execute("DROP TABLE sector_industry");
                statement.execute("DROP TABLE sector");
                statement.execute("DELETE FROM schema_migration WHERE version = 34");
            }
        });

        new SchemaMigrator(database).migrate();

        assertEquals(Map.of("OLDPAGE", "Chemicals", "NEWPAGE", "Financial Services", "NOVEL", "Unclassified"),
                sectors());
        assertEquals(22, (int) database.read(connection -> {
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM sector")) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }));
    }

    private Map<String, String> sectors() {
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
