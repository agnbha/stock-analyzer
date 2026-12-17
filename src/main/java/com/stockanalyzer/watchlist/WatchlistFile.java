package com.stockanalyzer.watchlist;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * The stocks on the Watchlist page: the file Grafana writes when a stock is ticked in a Watch column
 * ({@code grafana/watchlist.sql}), kept apart from the main database so that a dashboard can write it. Read only here,
 * and afresh each time, so a stock ticked a moment ago is in the next reading. No file or no table yet (nothing ever
 * ticked) is an empty Watchlist.
 */
public final class WatchlistFile {

    private static final Logger log = LoggerFactory.getLogger(WatchlistFile.class);

    private final Path path;
    private boolean warned;

    public WatchlistFile(Path path) {
        this.path = path;
    }

    /** The symbols on the Watchlist now, in alphabetical order. */
    public List<String> symbols() {
        if (!Files.isRegularFile(path)) {
            return List.of();
        }
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + path.toAbsolutePath());
             Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA query_only = 1");
            statement.execute("PRAGMA busy_timeout = 10000");
            List<String> symbols = new ArrayList<>();
            try (ResultSet rows = statement.executeQuery(
                    "SELECT symbol FROM watchlist WHERE watched = 1 ORDER BY symbol")) {
                while (rows.next()) {
                    symbols.add(rows.getString(1));
                }
            }
            warned = false;
            return symbols;
        } catch (SQLException e) {
            if (e.getMessage() != null && e.getMessage().contains("no such table")) {
                return List.of();
            }
            if (!warned) {
                log.warn("Could not read the Watchlist at {}: {}", path, e.getMessage());
                warned = true;
            }
            return List.of();
        }
    }
}
