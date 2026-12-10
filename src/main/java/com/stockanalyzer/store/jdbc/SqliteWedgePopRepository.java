package com.stockanalyzer.store.jdbc;

import com.stockanalyzer.store.Database;
import com.stockanalyzer.store.WedgePopRepository;
import com.stockanalyzer.wedgepop.WedgePop;
import com.stockanalyzer.wedgepop.WedgePopReading;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Types;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class SqliteWedgePopRepository implements WedgePopRepository {

    private final Database database;

    public SqliteWedgePopRepository(Database database) {
        this.database = database;
    }

    @Override
    public List<Listing> listings(String segment) {
        return database.read(connection -> {
            try (PreparedStatement select = connection.prepareStatement("""
                    SELECT i.id, i.symbol FROM instrument i
                    WHERE i.segment = ? AND EXISTS (SELECT 1 FROM daily_bar d WHERE d.instrument_id = i.id)
                    ORDER BY i.symbol, i.id""")) {
                select.setString(1, segment);
                List<Listing> listings = new ArrayList<>();
                try (ResultSet rs = select.executeQuery()) {
                    while (rs.next()) {
                        listings.add(new Listing(rs.getLong(1), rs.getString(2)));
                    }
                }
                return listings;
            }
        });
    }

    @Override
    public long save(long runAtEpoch, LocalDate asOf, int scanned, Map<Long, WedgePopReading> signals,
                     Map<Long, List<WedgePop>> pops, int keepRuns) {
        return database.inTransaction(connection -> {
            long runId;
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO wedge_pop_run (run_at, as_of, scanned) VALUES (?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                insert.setLong(1, runAtEpoch);
                insert.setString(2, asOf == null ? null : asOf.toString());
                insert.setInt(3, scanned);
                insert.executeUpdate();
                try (ResultSet keys = insert.getGeneratedKeys()) {
                    keys.next();
                    runId = keys.getLong(1);
                }
            }
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO wedge_pop_signal
                      (run_id, instrument_id, signal, recent_pop, as_of, close, ema10, ema20, low_date, low, pivot_date,
                       pivot, top_date, expected_top, pop_date, pop_close, stop, volume_ratio, gap, end_date, reason)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""")) {
                for (Map.Entry<Long, WedgePopReading> entry : signals.entrySet()) {
                    WedgePopReading r = entry.getValue();
                    WedgePop p = r.pop();
                    WedgePopReading.Wedge w = r.forming();
                    int i = 1;
                    insert.setLong(i++, runId);
                    insert.setLong(i++, entry.getKey());
                    insert.setString(i++, r.signal().name());
                    insert.setInt(i++, r.recentPop() ? 1 : 0);
                    insert.setString(i++, r.asOf().toString());
                    insert.setDouble(i++, r.close());
                    insert.setDouble(i++, r.ema10());
                    insert.setDouble(i++, r.ema20());
                    date(insert, i++, p != null ? p.lowDate() : w != null ? w.lowDate() : null);
                    JdbcSupport.setNullableDouble(insert, i++, p != null ? Double.valueOf(p.low())
                            : w != null ? Double.valueOf(w.low()) : null);
                    date(insert, i++, p != null ? p.pivotDate() : w != null ? w.pivotDate() : null);
                    JdbcSupport.setNullableDouble(insert, i++, p != null ? Double.valueOf(p.pivot())
                            : w != null ? Double.valueOf(w.pivot()) : null);
                    date(insert, i++, p != null ? p.topDate() : w != null ? w.topDate() : null);
                    JdbcSupport.setNullableDouble(insert, i++, p != null ? Double.valueOf(p.expectedTop())
                            : w != null ? Double.valueOf(w.expectedTop()) : null);
                    date(insert, i++, p == null ? null : p.popDate());
                    JdbcSupport.setNullableDouble(insert, i++, p == null ? null : p.popClose());
                    JdbcSupport.setNullableDouble(insert, i++, p == null ? null : p.stop());
                    JdbcSupport.setNullableDouble(insert, i++, p == null ? null : p.volumeRatio());
                    if (p == null) {
                        insert.setNull(i++, Types.INTEGER);
                    } else {
                        insert.setInt(i++, p.gap() ? 1 : 0);
                    }
                    date(insert, i++, p == null ? null : p.endDate());
                    insert.setString(i, r.reason());
                    insert.executeUpdate();
                }
            }
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("DELETE FROM wedge_pop");
            }
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO wedge_pop
                      (instrument_id, pop_date, low_date, low, pivot_date, pivot, top_date, expected_top, pop_close, stop,
                       volume_ratio, gap, end_date, end_reason)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)""")) {
                for (Map.Entry<Long, List<WedgePop>> entry : pops.entrySet()) {
                    for (WedgePop p : entry.getValue()) {
                        int i = 1;
                        insert.setLong(i++, entry.getKey());
                        insert.setString(i++, p.popDate().toString());
                        insert.setString(i++, p.lowDate().toString());
                        insert.setDouble(i++, p.low());
                        insert.setString(i++, p.pivotDate().toString());
                        insert.setDouble(i++, p.pivot());
                        insert.setString(i++, p.topDate().toString());
                        insert.setDouble(i++, p.expectedTop());
                        insert.setDouble(i++, p.popClose());
                        insert.setDouble(i++, p.stop());
                        insert.setDouble(i++, p.volumeRatio());
                        insert.setInt(i++, p.gap() ? 1 : 0);
                        date(insert, i++, p.endDate());
                        insert.setString(i, p.end() == null ? null : p.end().name());
                        insert.executeUpdate();
                    }
                }
            }
            try (PreparedStatement prune = connection.prepareStatement("""
                    DELETE FROM wedge_pop_signal WHERE run_id NOT IN
                      (SELECT id FROM wedge_pop_run ORDER BY id DESC LIMIT ?)""")) {
                prune.setInt(1, Math.max(1, keepRuns));
                prune.executeUpdate();
            }
            return runId;
        });
    }

    private static void date(PreparedStatement statement, int index, LocalDate date) throws java.sql.SQLException {
        if (date == null) {
            statement.setNull(index, Types.VARCHAR);
        } else {
            statement.setString(index, date.toString());
        }
    }

    @Override
    public void replaceAverages(Map<Long, Averages> averages) {
        database.inTransaction(connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("DELETE FROM stock_ema");
            }
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO stock_ema (instrument_id, as_of, close, ema10, ema20, ema50, ema200)
                    VALUES (?,?,?,?,?,?,?)""")) {
                for (Map.Entry<Long, Averages> entry : averages.entrySet()) {
                    Averages a = entry.getValue();
                    insert.setLong(1, entry.getKey());
                    insert.setString(2, a.asOf().toString());
                    insert.setDouble(3, a.close());
                    JdbcSupport.setNullableDouble(insert, 4, a.ema10());
                    JdbcSupport.setNullableDouble(insert, 5, a.ema20());
                    JdbcSupport.setNullableDouble(insert, 6, a.ema50());
                    JdbcSupport.setNullableDouble(insert, 7, a.ema200());
                    insert.addBatch();
                }
                insert.executeBatch();
            }
        });
    }
}
