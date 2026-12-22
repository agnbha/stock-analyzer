package com.stockanalyzer.store.jdbc;

import com.stockanalyzer.client.GttReader;
import com.stockanalyzer.store.Database;
import com.stockanalyzer.store.StopLossRepository;

import java.sql.PreparedStatement;
import java.util.List;

public final class SqliteStopLossRepository implements StopLossRepository {

    private final Database database;

    public SqliteStopLossRepository(Database database) {
        this.database = database;
    }

    @Override
    public void saveSuggestions(List<StoredStop> stops) {
        if (stops.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis() / 1000;
        database.inTransaction(connection -> {
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT OR REPLACE INTO stop_suggestion
                      (profile, symbol, session_date, next_session, quantity, close, stop, trigger_price, limit_price,
                       basis, computed_at)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?)""")) {
                for (StoredStop stop : stops) {
                    insert.setString(1, stop.profile());
                    insert.setString(2, stop.symbol());
                    insert.setString(3, stop.sessionDate().toString());
                    insert.setString(4, stop.nextSession().toString());
                    insert.setDouble(5, stop.quantity());
                    insert.setDouble(6, stop.close());
                    insert.setDouble(7, stop.stop());
                    insert.setDouble(8, stop.triggerPrice());
                    insert.setDouble(9, stop.limitPrice());
                    insert.setString(10, stop.basis());
                    insert.setLong(11, now);
                    insert.addBatch();
                }
                insert.executeBatch();
            }
        });
    }

    @Override
    public void replaceGtts(String profile, List<GttReader.Gtt> gtts, long readAtEpoch) {
        database.inTransaction(connection -> {
            try (PreparedStatement delete = connection.prepareStatement("DELETE FROM gtt_reading WHERE profile = ?")) {
                delete.setString(1, profile);
                delete.executeUpdate();
            }
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT OR REPLACE INTO gtt_reading
                      (profile, smart_order_id, symbol, exchange, quantity, trigger_price, trigger_direction,
                       transaction_type, order_type, limit_price, created_at, updated_at, expire_at, read_at)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)""")) {
                for (GttReader.Gtt gtt : gtts) {
                    insert.setString(1, profile);
                    insert.setString(2, gtt.id());
                    insert.setString(3, gtt.symbol());
                    insert.setString(4, gtt.exchange());
                    insert.setInt(5, gtt.quantity());
                    insert.setDouble(6, gtt.triggerPrice().doubleValue());
                    insert.setString(7, gtt.triggerDirection() == null ? "" : gtt.triggerDirection());
                    insert.setString(8, gtt.transactionType() == null ? "" : gtt.transactionType());
                    insert.setString(9, gtt.orderType());
                    JdbcSupport.setNullableDouble(insert, 10,
                            gtt.limitPrice() == null ? null : gtt.limitPrice().doubleValue());
                    insert.setString(11, gtt.createdAt());
                    insert.setString(12, gtt.updatedAt());
                    insert.setString(13, gtt.expireAt());
                    insert.setLong(14, readAtEpoch);
                    insert.addBatch();
                }
                insert.executeBatch();
            }
            try (PreparedStatement upsert = connection.prepareStatement("""
                    INSERT INTO gtt_read (profile, attempted_at, read_at, gtts, problem) VALUES (?,?,?,?,NULL)
                    ON CONFLICT (profile) DO UPDATE SET attempted_at = excluded.attempted_at,
                      read_at = excluded.read_at, gtts = excluded.gtts, problem = NULL""")) {
                upsert.setString(1, profile);
                upsert.setLong(2, readAtEpoch);
                upsert.setLong(3, readAtEpoch);
                upsert.setInt(4, gtts.size());
                upsert.executeUpdate();
            }
        });
    }

    @Override
    public void gttReadFailed(String profile, String problem, long attemptedAtEpoch) {
        database.inTransaction(connection -> {
            try (PreparedStatement upsert = connection.prepareStatement("""
                    INSERT INTO gtt_read (profile, attempted_at, read_at, gtts, problem) VALUES (?,?,NULL,NULL,?)
                    ON CONFLICT (profile) DO UPDATE SET attempted_at = excluded.attempted_at,
                      problem = excluded.problem""")) {
                upsert.setString(1, profile);
                upsert.setLong(2, attemptedAtEpoch);
                upsert.setString(3, problem);
                upsert.executeUpdate();
            }
        });
    }
}
