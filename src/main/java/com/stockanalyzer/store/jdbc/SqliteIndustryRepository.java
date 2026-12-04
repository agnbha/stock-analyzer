package com.stockanalyzer.store.jdbc;

import com.stockanalyzer.sector.NseQuoteClient.Classification;
import com.stockanalyzer.store.Database;
import com.stockanalyzer.store.IndustryRepository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.HashMap;
import java.util.Map;

public final class SqliteIndustryRepository implements IndustryRepository {

    private final Database database;

    public SqliteIndustryRepository(Database database) {
        this.database = database;
    }

    @Override
    public Map<Long, Long> checkedAt() {
        return database.read(connection -> {
            Map<Long, Long> checked = new HashMap<>();
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT instrument_id, fetched_at FROM nse_industry");
                 ResultSet rs = select.executeQuery()) {
                while (rs.next()) {
                    checked.put(rs.getLong(1), rs.getLong(2));
                }
            }
            return checked;
        });
    }

    @Override
    public void save(long instrumentId, Classification classification, String sectorCode, long nowEpoch) {
        database.inTransaction(connection -> {
            try (PreparedStatement upsert = connection.prepareStatement("""
                    INSERT OR REPLACE INTO nse_industry
                      (instrument_id, macro, sector, industry, basic_industry, sector_code, fetched_at)
                    VALUES (?,?,?,?,?,?,?)""")) {
                upsert.setLong(1, instrumentId);
                upsert.setString(2, classification == null ? null : classification.macro());
                upsert.setString(3, classification == null ? null : classification.sector());
                upsert.setString(4, classification == null ? null : classification.industry());
                upsert.setString(5, classification == null ? null : classification.basicIndustry());
                upsert.setString(6, sectorCode);
                upsert.setLong(7, nowEpoch);
                upsert.executeUpdate();
            }
        });
    }
}
