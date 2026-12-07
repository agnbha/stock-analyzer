package com.stockanalyzer.store;

import com.stockanalyzer.store.InstrumentRepository.Named;
import com.stockanalyzer.store.jdbc.SqliteInstrumentRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The company names the pages' symbol pickers search, as the instrument list gives them. The companies are made up. */
class InstrumentNameTest {

    @TempDir
    Path directory;

    private Database database;
    private SqliteInstrumentRepository instruments;

    @BeforeEach
    void setUp() {
        database = TestDatabase.open(directory);
        instruments = new SqliteInstrumentRepository(database);
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    @Test
    @DisplayName("each stock held takes its name by symbol and exchange; one not held, a blank name or another segment, none")
    void names() {
        long acme = instruments.findOrCreate("ACME", "NSE", "CASH");
        long acmeBse = instruments.findOrCreate("ACME", "BSE", "CASH");
        long future = instruments.findOrCreate("ACME", "NSE", "FNO");
        long blank = instruments.findOrCreate("BLANK", "NSE", "CASH");

        assertEquals(2, instruments.name("CASH", List.of(new Named("ACME", "NSE", " Acme Widgets "),
                new Named("ACME", "BSE", "Acme Widgets Ltd"), new Named("BLANK", "NSE", " "),
                new Named("NOTHELD", "NSE", "Not Held Industries"))));

        assertEquals("Acme Widgets", instruments.byId(acme).orElseThrow().name(), "trimmed");
        assertEquals("Acme Widgets Ltd", instruments.byId(acmeBse).orElseThrow().name(), "each exchange its own");
        assertNull(instruments.byId(future).orElseThrow().name(), "another segment is left alone");
        assertNull(instruments.byId(blank).orElseThrow().name(), "a blank name is no name");
        assertEquals(0, instruments.name("CASH", List.of(new Named("ACME", "NSE", "Acme Widgets"))),
                "the same name again changes nothing");
        assertEquals(1, instruments.name("CASH", List.of(new Named("ACME", "NSE", "Acme Widgets & Gears"))),
                "a company renamed takes its new name");
    }
}
