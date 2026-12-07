package com.stockanalyzer.store.jdbc;

import com.stockanalyzer.store.Database;
import com.stockanalyzer.store.HeldStockRepository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;

public final class SqliteHeldStockRepository implements HeldStockRepository {

    private final Database database;
    private final String profile;

    private SqliteHeldStockRepository(Database database, String profile) {
        this.database = database;
        this.profile = profile;
    }

    /** Sees only what {@code profile} holds. */
    public static SqliteHeldStockRepository of(Database database, String profile) {
        return new SqliteHeldStockRepository(database, profile);
    }

    /** Sees what every account holds, a row per account and stock. */
    public static SqliteHeldStockRepository everyAccount(Database database) {
        return new SqliteHeldStockRepository(database, null);
    }

    @Override
    public List<HeldStock> heldNow() {
        return database.read(connection -> {
            List<HeldStock> held = new ArrayList<>();
            try (PreparedStatement select = connection.prepareStatement("""
                    SELECT profile, symbol, quantity, average_cost FROM v_held_now
                    WHERE ? IS NULL OR profile = ? ORDER BY symbol, profile""")) {
                select.setString(1, profile);
                select.setString(2, profile);
                try (ResultSet rs = select.executeQuery()) {
                    while (rs.next()) {
                        held.add(new HeldStock(rs.getString("profile"), rs.getString("symbol"),
                                rs.getDouble("quantity"), rs.getDouble("average_cost")));
                    }
                }
            }
            return held;
        });
    }
}
