package com.stockanalyzer.store.jdbc;

import com.stockanalyzer.review.TradeReview;
import com.stockanalyzer.review.TradeReviewer;
import com.stockanalyzer.store.Database;
import com.stockanalyzer.store.TradeReviewRepository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

public final class SqliteTradeReviewRepository implements TradeReviewRepository {

    /**
     * Each fill with: the stock's reading in the last CAN SLIM and Wedge Pop runs before the fill that read it (within
     * a week of it) and whether any run came before; its Stage 2 EMAs in the session before, when it was in Stage 2
     * then; the stop suggested for its session; and for a sell, the average cost of the lots it closed.
     */
    private static final String PENDING = """
            SELECT t.id, t.instrument_id, t.session_date, t.side, t.product, t.price,
                   EXISTS (SELECT 1 FROM canslim_run r WHERE r.run_at < t.executed_ts) AS cs_ran,
                   cs.signal AS cs_signal, COALESCE(cs.pivot, cs.cleared_pivot) AS cs_pivot,
                   EXISTS (SELECT 1 FROM wedge_pop_run r WHERE r.run_at < t.executed_ts) AS wp_ran,
                   ws.signal AS wp_signal, ws.pivot AS wp_pivot,
                   s2.ema10 AS s2_ema10, s2.ema20 AS s2_ema20, s2.ema50 AS s2_ema50,
                   ss.stop AS stop, ss.basis AS stop_basis,
                   (SELECT SUM(l.quantity * l.buy_price) / SUM(l.quantity) FROM realized_lot l
                    WHERE l.sell_trade_id = t.id) AS cost
            FROM trade t
            JOIN instrument i ON i.id = t.instrument_id
            LEFT JOIN canslim_score cs ON cs.instrument_id = t.instrument_id AND cs.run_id = (
                SELECT MAX(s.run_id) FROM canslim_score s JOIN canslim_run r ON r.id = s.run_id
                WHERE s.instrument_id = t.instrument_id AND r.run_at < t.executed_ts
                  AND r.run_at >= t.executed_ts - 7 * 86400)
            LEFT JOIN wedge_pop_signal ws ON ws.instrument_id = t.instrument_id AND ws.run_id = (
                SELECT MAX(s.run_id) FROM wedge_pop_signal s JOIN wedge_pop_run r ON r.id = s.run_id
                WHERE s.instrument_id = t.instrument_id AND r.run_at < t.executed_ts
                  AND r.run_at >= t.executed_ts - 7 * 86400)
            LEFT JOIN stage2_stock s2 ON s2.instrument_id = t.instrument_id AND s2.run_id = (
                SELECT r.id FROM stage2_run r WHERE r.as_of < t.session_date ORDER BY r.as_of DESC LIMIT 1)
            LEFT JOIN stop_suggestion ss ON ss.profile = t.profile AND ss.symbol = i.symbol
             AND ss.next_session = t.session_date
            ORDER BY t.executed_ts, t.id""";

    private final Database database;

    public SqliteTradeReviewRepository(Database database) {
        this.database = database;
    }

    @Override
    public List<Pending> pending() {
        return database.read(connection -> {
            List<Pending> out = new ArrayList<>();
            try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(PENDING)) {
                while (rs.next()) {
                    TradeReviewer.Setup canSlim = new TradeReviewer.Setup(rs.getInt("cs_ran") == 1,
                            rs.getString("cs_signal"), number(rs, "cs_pivot"));
                    TradeReviewer.Setup wedgePop = new TradeReviewer.Setup(rs.getInt("wp_ran") == 1,
                            rs.getString("wp_signal"), number(rs, "wp_pivot"));
                    Double e10 = number(rs, "s2_ema10");
                    TradeReviewer.Emas stage2 = e10 == null ? null
                            : new TradeReviewer.Emas(e10, number(rs, "s2_ema20"), number(rs, "s2_ema50"));
                    Double stop = number(rs, "stop");
                    TradeReviewer.Stop suggested = stop == null ? null
                            : new TradeReviewer.Stop(stop, rs.getString("stop_basis"));
                    TradeReviewer.Facts facts = new TradeReviewer.Facts(rs.getLong("id"), rs.getString("side"),
                            rs.getString("product"), rs.getDouble("price"), canSlim, wedgePop, stage2, null, suggested,
                            number(rs, "cost"));
                    out.add(new Pending(rs.getLong("instrument_id"), LocalDate.parse(rs.getString("session_date")),
                            facts));
                }
            }
            return out;
        });
    }

    @Override
    public void replaceAll(List<TradeReview> reviews, long computedAtEpoch) {
        database.inTransaction(connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("DELETE FROM trade_review");
            }
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO trade_review (trade_id, code, reason, detail, level, vs_level_pct, cost, computed_at)
                    VALUES (?,?,?,?,?,?,?,?)""")) {
                for (TradeReview r : reviews) {
                    insert.setLong(1, r.tradeId());
                    insert.setString(2, r.code().name());
                    insert.setString(3, r.reason());
                    insert.setString(4, r.detail());
                    setNumber(insert, 5, r.level());
                    setNumber(insert, 6, r.vsLevelPct());
                    setNumber(insert, 7, r.cost());
                    insert.setLong(8, computedAtEpoch);
                    insert.addBatch();
                }
                insert.executeBatch();
            }
        });
    }

    private static Double number(ResultSet rs, String column) throws SQLException {
        double value = rs.getDouble(column);
        return rs.wasNull() ? null : value;
    }

    private static void setNumber(PreparedStatement statement, int index, Double value) throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.REAL);
        } else {
            statement.setDouble(index, value);
        }
    }
}
