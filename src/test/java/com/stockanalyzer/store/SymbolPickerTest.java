package com.stockanalyzer.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.stockanalyzer.store.InstrumentRepository.Named;
import com.stockanalyzer.store.jdbc.SqliteInstrumentRepository;
import com.stockanalyzer.util.JsonMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every page's Symbol box can be searched by the company's name: Grafana searches an option's text, so each option's
 * text is the symbol and the name, and its value the symbol alone. The companies are made up.
 */
class SymbolPickerTest {

    private static final Path DASHBOARDS = Path.of("grafana", "dashboards");

    @TempDir
    Path directory;

    private Database database;

    @BeforeEach
    void setUp() {
        database = TestDatabase.open(directory);
        SqliteInstrumentRepository instruments = new SqliteInstrumentRepository(database);
        long acme = instruments.findOrCreate("ACME", "NSE", "CASH");
        instruments.findOrCreate("BOLT", "NSE", "CASH");
        long crane = instruments.findOrCreate("CRANE", "BSE", "CASH");
        instruments.findOrCreate("DUSK", "NSE", "CASH");
        // Groww's names, as the scan stores them: ACME's and the BSE-only CRANE's.
        instruments.name("CASH", List.of(new Named("ACME", "NSE", "Acme Widgets"),
                new Named("CRANE", "BSE", "Crane Textiles")));
        database.inTransaction(connection -> {
            try (Statement statement = connection.createStatement()) {
                // NSE's own list names ACME too, and BOLT, which Groww's name has not reached yet.
                statement.execute("INSERT INTO nse_listed_company (symbol, name, series, isin, board, fetched_at) VALUES "
                        + "('ACME', 'ACME WIDGETS LIMITED', 'EQ', 'INE001A01011', 'main', 1), "
                        + "('BOLT', 'Bolt Industries Limited', 'EQ', 'INE002B01012', 'main', 1)");
                statement.execute("INSERT INTO company_profile (instrument_id, fetched_at) VALUES (" + acme + ", 1), ("
                        + crane + ", 1)");
            }
        });
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    /** Each page's Symbol box's options, text to value, in the order its query gives them. */
    private Map<String, Map<String, String>> pickers() throws IOException {
        Map<String, Map<String, String>> pickers = new TreeMap<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(DASHBOARDS, "*.json")) {
            for (Path file : files) {
                JsonNode root = JsonMapper.INSTANCE.readTree(Files.readString(file));
                for (JsonNode variable : root.path("templating").path("list")) {
                    if (!variable.path("name").asText().equals("symbol")) {
                        continue;
                    }
                    String page = file.getFileName().toString();
                    String query = variable.path("query").asText();
                    assertEquals(query, variable.path("definition").asText(), page + ": the box shows the query it runs");
                    String sql = query.replace("${profile:sqlstring}", "'main'")
                            .replace("${sector:sqlstring}", "'Unclassified'")
                            // The Watchlist's: two stocks on it, and the '-' that keeps the list from being empty.
                            .replace("${watched:sqlstring}", "'DUSK','ACME','-'");
                    assertTrue(!sql.contains("$"), page + ": " + sql);
                    pickers.put(page, database.read(connection -> {
                        Map<String, String> options = new LinkedHashMap<>();
                        try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
                            ResultSetMetaData meta = rs.getMetaData();
                            List<String> columns = new ArrayList<>();
                            for (int i = 1; i <= meta.getColumnCount(); i++) {
                                columns.add(meta.getColumnLabel(i));
                            }
                            // The SQLite plugin takes text and value apart only from these two columns, alone.
                            assertEquals(List.of("__text", "__value"), columns, page);
                            while (rs.next()) {
                                options.put(rs.getString(1), rs.getString(2));
                            }
                        }
                        return options;
                    }));
                }
            }
        }
        return pickers;
    }

    @Test
    @DisplayName("every Symbol box: the symbol and the company's name to search, the symbol alone as the value")
    void searchableByName() throws IOException {
        Map<String, Map<String, String>> pickers = pickers();

        assertEquals(List.of("02-candles-and-calls.json", "04-stock-trend.json", "05-watchlist.json", "06-canslim.json",
                "07-company-details.json", "12-announcements.json", "13-wedge-pop.json", "14-setups.json", "16-stage-2.json"),
                new ArrayList<>(pickers.keySet()));
        Map<String, String> every = new LinkedHashMap<>();
        every.put("ACME · Acme Widgets", "ACME");
        every.put("BOLT · Bolt Industries Limited", "BOLT");
        every.put("CRANE · Crane Textiles", "CRANE");
        every.put("DUSK", "DUSK");
        assertEquals(every, pickers.get("04-stock-trend.json"),
                "Groww's name first, NSE's list's when Groww's has not been stored, the symbol alone when neither names it");
        assertEquals(Map.of("ACME · Acme Widgets", "ACME", "CRANE · Crane Textiles", "CRANE"),
                pickers.get("07-company-details.json"), "the companies whose page is held");
        Map<String, String> announcements = new LinkedHashMap<>();
        announcements.put("CAN SLIM symbols", "CAN SLIM symbols");
        announcements.put("Wedge Pop symbols", "Wedge Pop symbols");
        announcements.putAll(every);
        assertEquals(announcements, pickers.get("12-announcements.json"), "the CAN SLIM and Wedge Pop choices first");
        Map<String, String> watched = new LinkedHashMap<>();
        watched.put("ACME · Acme Widgets", "ACME");
        watched.put("DUSK", "DUSK");
        assertEquals(watched, pickers.get("05-watchlist.json"), "the stocks on the watchlist and the ones held (none here), by symbol");
    }
}
