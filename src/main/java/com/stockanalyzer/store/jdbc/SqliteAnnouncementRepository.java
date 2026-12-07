package com.stockanalyzer.store.jdbc;

import com.stockanalyzer.announcements.Announcement;
import com.stockanalyzer.announcements.AnnouncementMarker.Marker;
import com.stockanalyzer.announcements.NseListedCompaniesClient.Listing;
import com.stockanalyzer.announcements.Twins;
import com.stockanalyzer.canslim.GrowwInstrumentCatalog.BseEquity;
import com.stockanalyzer.store.AnnouncementRepository;
import com.stockanalyzer.store.Database;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
                    INSERT INTO announcement (id, exchange, symbol, company, category, announced_at, text, file_url,
                                              marker, marker_reason, fetched_at)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?)
                    ON CONFLICT(id) DO NOTHING""")) {
                for (Marked marked : announcements) {
                    Announcement a = marked.announcement();
                    insert.setString(1, a.id());
                    insert.setString(2, a.exchange());
                    insert.setString(3, a.symbol());
                    insert.setString(4, a.company());
                    insert.setString(5, a.category());
                    insert.setLong(6, a.announcedAt());
                    insert.setString(7, a.text());
                    insert.setString(8, a.fileUrl());
                    insert.setInt(9, marked.marker().value());
                    insert.setString(10, marked.marker().reason());
                    insert.setLong(11, nowEpoch);
                    added += insert.executeUpdate();
                }
            }
            return added;
        });
    }

    @Override
    public Long lastReadAt(String exchange) {
        return database.read(connection -> {
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT MAX(read_at) FROM announcement_read WHERE exchange = ?")) {
                select.setString(1, exchange);
                try (ResultSet rs = select.executeQuery()) {
                    long value = rs.getLong(1);
                    return rs.wasNull() ? null : value;
                }
            }
        });
    }

    @Override
    public void recordRead(String exchange, long readAt, int inFeed, int kept, int added, Long oldestAt,
                           Long newestAt) {
        database.inTransaction(connection -> {
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT OR REPLACE INTO announcement_read (exchange, read_at, in_feed, kept, added, oldest_at,
                                                              newest_at)
                    VALUES (?,?,?,?,?,?,?)""")) {
                insert.setString(1, exchange);
                insert.setLong(2, readAt);
                insert.setInt(3, inFeed);
                insert.setInt(4, kept);
                insert.setInt(5, added);
                setLong(insert, 6, oldestAt);
                setLong(insert, 7, newestAt);
                insert.executeUpdate();
            }
            try (PreparedStatement prune = connection.prepareStatement(
                    "DELETE FROM announcement_read WHERE read_at < ?")) {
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
                    "SELECT id, category, text, marker, marker_reason FROM announcement");
                 ResultSet rs = select.executeQuery()) {
                while (rs.next()) {
                    held.add(new Held(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getString(5)));
                }
            }
            int changed = 0;
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE announcement SET marker = ?, marker_reason = ? WHERE id = ?")) {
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
                 ResultSet rs = statement.executeQuery("SELECT id, company FROM announcement WHERE exchange = 'NSE' AND symbol IS NULL")) {
                while (rs.next()) {
                    held.add(new Held(rs.getString(1), rs.getString(2)));
                }
            }
            int matched = 0;
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE announcement SET symbol = ? WHERE id = ?")) {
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

    @Override
    public List<BseEquity> bseEquities() {
        return database.read(connection -> {
            List<BseEquity> equities = new ArrayList<>();
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery("""
                         SELECT scrip_code, symbol, name, isin, series, nse_symbol FROM bse_listed_company
                         ORDER BY scrip_code""")) {
                while (rs.next()) {
                    equities.add(new BseEquity(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                            rs.getString(5), rs.getString(6)));
                }
            }
            return equities;
        });
    }

    @Override
    public long bseEquitiesFetchedAt() {
        return database.read(connection -> {
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery("SELECT COALESCE(MAX(fetched_at), 0) FROM bse_listed_company")) {
                return rs.getLong(1);
            }
        });
    }

    @Override
    public void replaceBseEquities(List<BseEquity> equities, long nowEpoch) {
        database.inTransaction(connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("DELETE FROM bse_listed_company");
            }
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT OR REPLACE INTO bse_listed_company (scrip_code, symbol, name, isin, series, nse_symbol,
                                                               fetched_at)
                    VALUES (?,?,?,?,?,?,?)""")) {
                for (BseEquity e : equities) {
                    insert.setString(1, e.scripCode());
                    insert.setString(2, e.symbol());
                    insert.setString(3, e.name());
                    insert.setString(4, e.isin());
                    insert.setString(5, e.series());
                    insert.setString(6, e.nseSymbol());
                    insert.setLong(7, nowEpoch);
                    insert.addBatch();
                }
                insert.executeBatch();
            }
        });
    }

    @Override
    public int pairTwins(long sinceEpoch, long windowSeconds) {
        return database.inTransaction(connection -> {
            List<Twins.Filing> bse = new ArrayList<>();
            Map<String, String> held = new java.util.HashMap<>();
            try (PreparedStatement select = connection.prepareStatement("""
                    SELECT id, symbol, announced_at, same_as FROM announcement
                    WHERE exchange = 'BSE' AND symbol IS NOT NULL AND announced_at >= ?""")) {
                select.setLong(1, sinceEpoch);
                try (ResultSet rs = select.executeQuery()) {
                    while (rs.next()) {
                        bse.add(new Twins.Filing(rs.getString(1), rs.getString(2), rs.getLong(3)));
                        held.put(rs.getString(1), rs.getString(4));
                    }
                }
            }
            // NSE filings paired with older BSE ones, which are not paired again, are taken.
            Set<String> taken = new HashSet<>();
            try (PreparedStatement select = connection.prepareStatement("""
                    SELECT same_as FROM announcement
                    WHERE exchange = 'BSE' AND same_as IS NOT NULL AND announced_at < ?""")) {
                select.setLong(1, sinceEpoch);
                try (ResultSet rs = select.executeQuery()) {
                    while (rs.next()) {
                        taken.add(rs.getString(1));
                    }
                }
            }
            List<Twins.Filing> nse = new ArrayList<>();
            try (PreparedStatement select = connection.prepareStatement("""
                    SELECT id, symbol, announced_at FROM announcement
                    WHERE exchange = 'NSE' AND symbol IS NOT NULL AND announced_at >= ?""")) {
                select.setLong(1, sinceEpoch - windowSeconds);
                try (ResultSet rs = select.executeQuery()) {
                    while (rs.next()) {
                        if (!taken.contains(rs.getString(1))) {
                            nse.add(new Twins.Filing(rs.getString(1), rs.getString(2), rs.getLong(3)));
                        }
                    }
                }
            }
            Map<String, String> pairs = Twins.pair(nse, bse, windowSeconds);
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE announcement SET same_as = ? WHERE id = ?")) {
                for (Twins.Filing b : bse) {
                    String twin = pairs.get(b.id());
                    if (!java.util.Objects.equals(twin, held.get(b.id()))) {
                        update.setString(1, twin);
                        update.setString(2, b.id());
                        update.addBatch();
                    }
                }
                update.executeBatch();
            }
            return pairs.size();
        });
    }
}
