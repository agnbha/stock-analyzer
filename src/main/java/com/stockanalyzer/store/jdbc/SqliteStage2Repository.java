package com.stockanalyzer.store.jdbc;

import com.stockanalyzer.stage2.Stage2Analyzer;
import com.stockanalyzer.stage2.Stage2Reading;
import com.stockanalyzer.store.Database;
import com.stockanalyzer.store.Stage2Repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

public final class SqliteStage2Repository implements Stage2Repository {

    private final Database database;

    public SqliteStage2Repository(Database database) {
        this.database = database;
    }

    @Override
    public long save(long runAtEpoch, LocalDate asOf, int ranked, Map<Long, Stage2Reading> members, int keepRuns) {
        return database.inTransaction(connection -> {
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM stage2_stock WHERE run_id IN (SELECT id FROM stage2_run WHERE as_of = ?)")) {
                delete.setString(1, asOf.toString());
                delete.executeUpdate();
            }
            try (PreparedStatement delete = connection.prepareStatement("DELETE FROM stage2_run WHERE as_of = ?")) {
                delete.setString(1, asOf.toString());
                delete.executeUpdate();
            }
            long runId;
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO stage2_run (run_at, as_of, ranked, members) VALUES (?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                insert.setLong(1, runAtEpoch);
                insert.setString(2, asOf.toString());
                insert.setInt(3, ranked);
                insert.setInt(4, members.size());
                insert.executeUpdate();
                try (ResultSet keys = insert.getGeneratedKeys()) {
                    keys.next();
                    runId = keys.getLong(1);
                }
            }
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO stage2_stock (run_id, instrument_id, as_of, signal, close, low, ema10, ema20, ema50,
                                              pivot_ema, pivot, mdt, mdt30, mdt_rank, mdt30_rank)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""")) {
                for (Map.Entry<Long, Stage2Reading> entry : members.entrySet()) {
                    Stage2Reading r = entry.getValue();
                    Stage2Analyzer.Measures m = r.measures();
                    int i = 1;
                    insert.setLong(i++, runId);
                    insert.setLong(i++, entry.getKey());
                    insert.setString(i++, m.asOf().toString());
                    insert.setString(i++, r.signal().name());
                    insert.setDouble(i++, m.close());
                    insert.setDouble(i++, m.low());
                    insert.setDouble(i++, m.ema10());
                    insert.setDouble(i++, m.ema20());
                    insert.setDouble(i++, m.ema50());
                    insert.setInt(i++, r.standing().pivotEma());
                    insert.setDouble(i++, r.standing().pivot());
                    insert.setDouble(i++, m.mdt());
                    insert.setDouble(i++, m.mdt30());
                    insert.setInt(i++, r.mdtRank());
                    insert.setInt(i, r.mdt30Rank());
                    insert.addBatch();
                }
                insert.executeBatch();
            }
            try (PreparedStatement prune = connection.prepareStatement("""
                    DELETE FROM stage2_stock WHERE run_id NOT IN
                      (SELECT id FROM stage2_run ORDER BY as_of DESC LIMIT ?)""")) {
                prune.setInt(1, Math.max(1, keepRuns));
                prune.executeUpdate();
            }
            try (PreparedStatement prune = connection.prepareStatement("""
                    DELETE FROM stage2_run WHERE id NOT IN
                      (SELECT id FROM stage2_run ORDER BY as_of DESC LIMIT ?)""")) {
                prune.setInt(1, Math.max(1, keepRuns));
                prune.executeUpdate();
            }
            return runId;
        });
    }

    @Override
    public Set<LocalDate> sessionsStored() {
        return database.read(connection -> {
            Set<LocalDate> sessions = new TreeSet<>();
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery("SELECT as_of FROM stage2_run")) {
                while (rs.next()) {
                    sessions.add(LocalDate.parse(rs.getString(1)));
                }
            }
            return sessions;
        });
    }
}
