package com.stockanalyzer.store.jdbc;

import com.stockanalyzer.announcements.Announcement;
import com.stockanalyzer.announcements.AnnouncementMarker.Marker;
import com.stockanalyzer.announcements.NseListedCompaniesClient.Listing;
import com.stockanalyzer.store.AnnouncementRepository;
import com.stockanalyzer.store.Database;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Function;

public final class SqliteAnnouncementRepository implements AnnouncementRepository {

    /** How long the log of the feed's reads is kept. */
    private static final long READS_KEPT_SECONDS = 30L * 86_400;

    private final Database database;

    public SqliteAnnouncementRepository(Database database) {
        this.database = database;
    }

    @Override
    public int save(List<Marked> announcements, long nowEpoch) {
        return database.inTransaction(connection -> {
            int added = 0;
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO nse_announcement (id, symbol, company, category, announced_at, text, file_url, marker,
                                                  marker_reason, fetched_at)
                    VALUES (?,?,?,?,?,?,?,?,?,?)
                    ON CONFLICT(id) DO NOTHING""")) {
                for (Marked marked : announcements) {
                    Announcement a = marked.announcement();
                    insert.setString(1, a.id());
                    insert.setString(2, a.symbol());
                    insert.setString(3, a.company());
                    insert.setString(4, a.category());
                    insert.setLong(5, a.announcedAt());
                    insert.setString(6, a.text());
                    insert.setString(7, a.fileUrl());
                    insert.setInt(8, marked.marker().value());
                    insert.setString(9, marked.marker().reason());
                    insert.setLong(10, nowEpoch);
                    added += insert.executeUpdate();
                }
            }
            return added;
        });
    }

    @Override
    public Long lastReadAt() {
        return database.read(connection -> {
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery("SELECT MAX(read_at) FROM nse_announcement_read")) {
                long value = rs.getLong(1);
                return rs.wasNull() ? null : value;
            }
        });
    }

    @Override
    public void recordRead(long readAt, int inFeed, int kept, int added, Long oldestAt, Long newestAt) {
        database.inTransaction(connection -> {
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT OR REPLACE INTO nse_announcement_read (read_at, in_feed, kept, added, oldest_at, newest_at)
                    VALUES (?,?,?,?,?,?)""")) {
                insert.setLong(1, readAt);
                insert.setInt(2, inFeed);
                insert.setInt(3, kept);
                insert.setInt(4, added);
                setLong(insert, 5, oldestAt);
                setLong(insert, 6, newestAt);
                insert.executeUpdate();
            }
            try (PreparedStatement prune = connection.prepareStatement(
                    "DELETE FROM nse_announcement_read WHERE read_at < ?")) {
                prune.setLong(1, readAt - READS_KEPT_SECONDS);
                prune.executeUpdate();
            }
        });
    }

    private static void setLong(PreparedStatement statement, int index, Long value) throws java.sql.SQLException {
        if (value == null) {
            statement.setNull(index, Types.INTEGER);
        } else {
            statement.setLong(index, value);
        }
    }

    @Override
    public int remark(BiFunction<String, String, Marker> marker) {
        return database.inTransaction(connection -> {
            record Held(String id, String category, String text, int marker, String reason) {
            }
            List<Held> held = new ArrayList<>();
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT id, category, text, marker, marker_reason FROM nse_announcement");
                 ResultSet rs = select.executeQuery()) {
                while (rs.next()) {
                    held.add(new Held(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getString(5)));
                }
            }
            int changed = 0;
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE nse_announcement SET marker = ?, marker_reason = ? WHERE id = ?")) {
                for (Held h : held) {
                    Marker now = marker.apply(h.category(), h.text());
                    if (now.value() != h.marker() || !now.reason().equals(h.reason())) {
                        update.setInt(1, now.value());
                        update.setString(2, now.reason());
                        update.setString(3, h.id());
                        update.addBatch();
                        if (now.value() != h.marker()) {
                            changed++;
                        }
                    }
                }
                update.executeBatch();
            }
            return changed;
        });
    }

    @Override
    public List<Listing> listings() {
        return database.read(connection -> {
            List<Listing> listings = new ArrayList<>();
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery(
                         "SELECT symbol, name, series, isin, board FROM nse_listed_company ORDER BY symbol")) {
                while (rs.next()) {
                    listings.add(new Listing(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                            rs.getString(5)));
                }
            }
            return listings;
        });
    }

    @Override
    public long listingsFetchedAt() {
        return database.read(connection -> {
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery("SELECT COALESCE(MAX(fetched_at), 0) FROM nse_listed_company")) {
                return rs.getLong(1);
            }
        });
    }

    @Override
    public void replaceListings(List<Listing> listings, long nowEpoch) {
        database.inTransaction(connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("DELETE FROM nse_listed_company");
            }
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT OR REPLACE INTO nse_listed_company (symbol, name, series, isin, board, fetched_at)
                    VALUES (?,?,?,?,?,?)""")) {
                for (Listing l : listings) {
                    insert.setString(1, l.symbol());
                    insert.setString(2, l.name());
                    insert.setString(3, l.series());
                    insert.setString(4, l.isin());
                    insert.setString(5, l.board());
                    insert.setLong(6, nowEpoch);
                    insert.addBatch();
                }
                insert.executeBatch();
            }
        });
    }

    @Override
    public int matchSymbols(Function<String, String> symbolOf) {
        return database.inTransaction(connection -> {
            record Held(String id, String company) {
            }
            List<Held> held = new ArrayList<>();
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery("SELECT id, company FROM nse_announcement WHERE symbol IS NULL")) {
                while (rs.next()) {
                    held.add(new Held(rs.getString(1), rs.getString(2)));
                }
            }
            int matched = 0;
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE nse_announcement SET symbol = ? WHERE id = ?")) {
                for (Held h : held) {
                    String symbol = symbolOf.apply(h.company());
                    if (symbol != null) {
                        update.setString(1, symbol);
                        update.setString(2, h.id());
                        update.addBatch();
                        matched++;
                    }
                }
                update.executeBatch();
            }
            return matched;
        });
    }
}
