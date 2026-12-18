package com.stockanalyzer.store.jdbc;

import com.stockanalyzer.marketwatch.NewHighsLows;
import com.stockanalyzer.store.Database;
import com.stockanalyzer.store.MarketWatchRepository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

public final class SqliteMarketWatchRepository implements MarketWatchRepository {

    /** The scope the whole market's rows are stored under, as the page's Charts show box names it. */
    static final String WHOLE_MARKET = "Whole Market";

    private final Database database;

    public SqliteMarketWatchRepository(Database database) {
        this.database = database;
    }

    @Override
    public void replace(String index, int position, List<String> symbols, String exchange, String source, long nowEpoch) {
        database.inTransaction(connection -> {
            try (PreparedStatement delete = connection.prepareStatement("DELETE FROM index_member WHERE index_name = ?")) {
                delete.setString(1, index);
                delete.executeUpdate();
            }
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT OR IGNORE INTO index_member (index_name, symbol, exchange, index_position, source, fetched_at)
                    VALUES (?,?,?,?,?,?)""")) {
                for (String symbol : symbols) {
                    insert.setString(1, index);
                    insert.setString(2, symbol);
                    insert.setString(3, exchange);
                    insert.setInt(4, position);
                    insert.setString(5, source);
                    insert.setLong(6, nowEpoch);
                    insert.addBatch();
                }
                insert.executeBatch();
            }
        });
    }

    @Override
    public void reorder(String index, int position) {
        database.inTransaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE index_member SET index_position = ? WHERE index_name = ?")) {
                update.setInt(1, position);
                update.setString(2, index);
                update.executeUpdate();
            }
        });
    }

    @Override
    public int retainOnly(Collection<String> indices) {
        Set<String> keep = Set.copyOf(indices);
        int[] dropped = {0};
        database.inTransaction(connection -> {
            List<String> held = new ArrayList<>();
            try (PreparedStatement select = connection.prepareStatement("SELECT DISTINCT index_name FROM index_member");
                 ResultSet rs = select.executeQuery()) {
                while (rs.next()) {
                    held.add(rs.getString(1));
                }
            }
            try (PreparedStatement delete = connection.prepareStatement("DELETE FROM index_member WHERE index_name = ?")) {
                for (String index : held) {
                    if (!keep.contains(index)) {
                        delete.setString(1, index);
                        delete.executeUpdate();
                        dropped[0]++;
                    }
                }
            }
        });
        return dropped[0];
    }

    @Override
    public Map<String, Integer> counts() {
        return database.read(connection -> {
            Map<String, Integer> counts = new LinkedHashMap<>();
            try (PreparedStatement select = connection.prepareStatement("""
                    SELECT index_name, COUNT(*) FROM index_member GROUP BY index_name
                    ORDER BY MIN(index_position), index_name""");
                 ResultSet rs = select.executeQuery()) {
                while (rs.next()) {
                    counts.put(rs.getString(1), rs.getInt(2));
                }
            }
            return counts;
        });
    }

    @Override
    public List<BarSpan> barSpans(String segment) {
        return database.read(connection -> {
            List<BarSpan> spans = new ArrayList<>();
            // A stock of the market is one with a bar in the ten days to the latest session: listed, and priced by the
            // nightly scan. Its first and last bar come from the primary key, one seek each.
            try (PreparedStatement select = connection.prepareStatement("""
                    WITH latest AS (SELECT MAX(session_date) AS last_day FROM daily_bar),
                    wanted AS (
                      SELECT symbol, exchange, 1 AS member FROM index_member
                      UNION ALL
                      SELECT i.symbol, i.exchange, 0
                      FROM instrument i CROSS JOIN latest
                      WHERE i.segment = ?
                        AND EXISTS (SELECT 1 FROM daily_bar b WHERE b.instrument_id = i.id
                                    AND b.session_date >= date(latest.last_day, '-10 days'))
                    ),
                    stocks AS (SELECT symbol, exchange, MAX(member) AS member FROM wanted GROUP BY symbol, exchange)
                    SELECT s.symbol, s.exchange, s.member,
                           (SELECT MIN(b.session_date) FROM daily_bar b WHERE b.instrument_id = i.id),
                           (SELECT MAX(b.session_date) FROM daily_bar b WHERE b.instrument_id = i.id),
                           r.asked_from
                    FROM stocks s
                    LEFT JOIN instrument i ON i.symbol = s.symbol AND i.exchange = s.exchange AND i.segment = ?
                    LEFT JOIN daily_bar_reach r ON r.instrument_id = i.id
                    ORDER BY s.member DESC, s.symbol, s.exchange""")) {
                select.setString(1, segment);
                select.setString(2, segment);
                try (ResultSet rs = select.executeQuery()) {
                    while (rs.next()) {
                        spans.add(new BarSpan(rs.getString(1), rs.getString(2), rs.getInt(3) == 1, date(rs.getString(4)),
                                date(rs.getString(5)), date(rs.getString(6))));
                    }
                }
            }
            return spans;
        });
    }

    @Override
    public void markAsked(long instrumentId, LocalDate from, long nowEpoch) {
        database.inTransaction(connection -> {
            try (PreparedStatement upsert = connection.prepareStatement("""
                    INSERT INTO daily_bar_reach (instrument_id, asked_from, asked_at) VALUES (?,?,?)
                    ON CONFLICT (instrument_id) DO UPDATE SET
                      asked_from = MIN(daily_bar_reach.asked_from, excluded.asked_from), asked_at = excluded.asked_at""")) {
                upsert.setLong(1, instrumentId);
                upsert.setString(2, from.toString());
                upsert.setLong(3, nowEpoch);
                upsert.executeUpdate();
            }
        });
    }

    @Override
    public Optional<LocalDate> latestSession() {
        return database.read(connection -> {
            try (PreparedStatement select = connection.prepareStatement("SELECT MAX(session_date) FROM daily_bar");
                 ResultSet rs = select.executeQuery()) {
                return Optional.ofNullable(rs.next() ? date(rs.getString(1)) : null);
            }
        });
    }

    @Override
    public Map<String, Double> previousCloses(String segment, LocalDate session) {
        return database.read(connection -> {
            Map<String, Double> closes = new LinkedHashMap<>();
            try (PreparedStatement select = connection.prepareStatement("""
                    SELECT i.exchange, i.symbol, b.close
                    FROM daily_bar b
                    JOIN instrument i ON i.id = b.instrument_id AND i.segment = ?
                    WHERE b.session_date = (SELECT MAX(session_date) FROM daily_bar WHERE session_date < ?)
                      AND b.close IS NOT NULL
                    ORDER BY i.exchange, i.symbol""")) {
                select.setString(1, segment);
                select.setString(2, session.toString());
                try (ResultSet rs = select.executeQuery()) {
                    while (rs.next()) {
                        closes.put(rs.getString(1) + "_" + rs.getString(2), rs.getDouble(3));
                    }
                }
            }
            return closes;
        });
    }

    @Override
    public void saveLiveBreadth(LiveBreadth reading, long nowEpoch) {
        database.inTransaction(connection -> {
            try (PreparedStatement upsert = connection.prepareStatement("""
                    INSERT OR REPLACE INTO live_breadth
                      (ts_epoch, session_date, above, below, unchanged, counted, asked, up_2pct, down_2pct, up_5pct,
                       down_5pct, recorded_at)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?)""")) {
                upsert.setLong(1, reading.tsEpoch());
                upsert.setString(2, reading.session().toString());
                upsert.setInt(3, reading.above());
                upsert.setInt(4, reading.below());
                upsert.setInt(5, reading.unchanged());
                upsert.setInt(6, reading.counted());
                upsert.setInt(7, reading.asked());
                upsert.setInt(8, reading.upBy2());
                upsert.setInt(9, reading.downBy2());
                upsert.setInt(10, reading.upBy5());
                upsert.setInt(11, reading.downBy5());
                upsert.setLong(12, nowEpoch);
                upsert.executeUpdate();
            }
        });
    }

    @Override
    public void saveLivePrices(LocalDate session, long tsEpoch, List<LivePrice> prices) {
        database.inTransaction(connection -> {
            try (PreparedStatement drop = connection.prepareStatement("DELETE FROM live_price WHERE session_date <> ?")) {
                drop.setString(1, session.toString());
                drop.executeUpdate();
            }
            try (PreparedStatement upsert = connection.prepareStatement("""
                    INSERT OR REPLACE INTO live_price (exchange, symbol, session_date, ts_epoch, price, previous_close)
                    VALUES (?,?,?,?,?,?)""")) {
                for (LivePrice price : prices) {
                    upsert.setString(1, price.exchange());
                    upsert.setString(2, price.symbol());
                    upsert.setString(3, session.toString());
                    upsert.setLong(4, tsEpoch);
                    upsert.setDouble(5, price.price());
                    upsert.setDouble(6, price.previousClose());
                    upsert.addBatch();
                }
                upsert.executeBatch();
            }
        });
    }

    @Override
    public int pruneLiveBreadth(int keepSessions) {
        int[] dropped = {0};
        database.inTransaction(connection -> {
            try (PreparedStatement delete = connection.prepareStatement("""
                    DELETE FROM live_breadth WHERE session_date NOT IN (
                      SELECT DISTINCT session_date FROM live_breadth ORDER BY session_date DESC LIMIT ?)""")) {
                delete.setInt(1, Math.max(keepSessions, 0));
                dropped[0] = delete.executeUpdate();
            }
            try (PreparedStatement delete = connection.prepareStatement("""
                    DELETE FROM index_live_breadth WHERE session_date NOT IN (
                      SELECT DISTINCT session_date FROM live_breadth ORDER BY session_date DESC LIMIT ?)""")) {
                delete.setInt(1, Math.max(keepSessions, 0));
                delete.executeUpdate();
            }
        });
        return dropped[0];
    }

    /**
     * Counts each index's members priced at the minute {@code tsEpoch} the way the whole market's reading counts them
     * (in paise, a move of 2% or 5% from the previous close in whole hundredths), from the prices just kept in
     * {@code live_price}, and stores a row an index. A member not priced this minute is not counted.
     */
    @Override
    public void saveIndexLiveBreadth(LocalDate session, long tsEpoch, long nowEpoch) {
        database.inTransaction(connection -> {
            try (PreparedStatement upsert = connection.prepareStatement("""
                    INSERT OR REPLACE INTO index_live_breadth
                      (index_name, ts_epoch, session_date, above, below, unchanged, counted, asked, up_2pct, down_2pct,
                       up_5pct, down_5pct, recorded_at)
                    SELECT m.index_name, ?, ?,
                           COALESCE(SUM(p.paise > p.before), 0), COALESCE(SUM(p.paise < p.before), 0),
                           COALESCE(SUM(p.paise = p.before), 0), COUNT(p.paise),
                           (SELECT COUNT(*) FROM index_member a WHERE a.index_name = m.index_name),
                           COALESCE(SUM(p.before > 0 AND 100 * (p.paise - p.before) >= 2 * p.before), 0),
                           COALESCE(SUM(p.before > 0 AND 100 * (p.paise - p.before) <= -2 * p.before), 0),
                           COALESCE(SUM(p.before > 0 AND 100 * (p.paise - p.before) >= 5 * p.before), 0),
                           COALESCE(SUM(p.before > 0 AND 100 * (p.paise - p.before) <= -5 * p.before), 0), ?
                    FROM index_member m
                    JOIN (SELECT exchange, symbol, CAST(ROUND(price * 100) AS INTEGER) AS paise,
                                 CAST(ROUND(previous_close * 100) AS INTEGER) AS before
                          FROM live_price WHERE session_date = ? AND ts_epoch = ?) p
                      ON p.exchange = m.exchange AND p.symbol = m.symbol
                    GROUP BY m.index_name""")) {
                upsert.setLong(1, tsEpoch);
                upsert.setString(2, session.toString());
                upsert.setLong(3, nowEpoch);
                upsert.setString(4, session.toString());
                upsert.setLong(5, tsEpoch);
                upsert.executeUpdate();
            }
        });
    }

    /**
     * One pass over every stock's bars with four moving averages beside each close, counted a session at a time, then
     * written as a row a session and average. A stock is counted for an average once it has that many sessions. A close
     * equal to its average (a stock that has not moved) is neither above nor below it: the difference is rounded to six
     * places first, so a float's last digit does not decide.
     */
    @Override
    public int rebuildBreadth(String segment, long nowEpoch) {
        int[] written = {0};
        database.inTransaction(connection -> {
            for (String table : List.of("market_breadth", "index_breadth")) {
                try (PreparedStatement delete = connection.prepareStatement("DELETE FROM " + table)) {
                    delete.executeUpdate();
                }
            }
            for (boolean byIndex : new boolean[]{false, true}) {
                try (PreparedStatement insert = connection.prepareStatement(breadthInsert(byIndex))) {
                    insert.setString(1, segment);
                    for (int i = 0; i < BREADTH_AVERAGES.size(); i++) {
                        insert.setLong(2 + i, nowEpoch);
                    }
                    int rows = insert.executeUpdate();
                    if (!byIndex) {
                        written[0] = rows;
                    }
                }
            }
        });
        return written[0];
    }

    /**
     * The breadth insert: over every stock into {@code market_breadth}, or with {@code byIndex} over each index's members
     * (a stock in two indices counted in each) into {@code index_breadth}. Parameters: the segment, then the time to
     * stamp each average's rows with.
     */
    static String breadthInsert(boolean byIndex) {
        String scope = byIndex ? "m.index_name, " : "";
        String key = byIndex ? "index_name, " : "";
        StringBuilder sql = new StringBuilder("WITH averaged AS (\n  SELECT " + scope
                + "b.session_date, b.ts_epoch, b.close");
        for (int days : BREADTH_AVERAGES) {
            sql.append(",\n         AVG(b.close) OVER w").append(days).append(" AS sma").append(days)
                    .append(", COUNT(*) OVER w").append(days).append(" AS n").append(days);
        }
        sql.append("\n  FROM daily_bar b\n  JOIN instrument i ON i.id = b.instrument_id AND i.segment = ?\n");
        if (byIndex) {
            sql.append("  JOIN index_member m ON m.symbol = i.symbol AND m.exchange = i.exchange\n");
        }
        sql.append("  WHERE b.close IS NOT NULL\n  WINDOW ");
        List<String> windows = new ArrayList<>();
        for (int days : BREADTH_AVERAGES) {
            windows.add("w" + days + " AS (PARTITION BY " + scope + "b.instrument_id ORDER BY b.session_date ROWS BETWEEN "
                    + (days - 1) + " PRECEDING AND CURRENT ROW)");
        }
        sql.append(String.join(",\n         ", windows)).append("\n),\ndays AS MATERIALIZED (\n  SELECT ").append(key)
                .append("session_date, MIN(ts_epoch) AS ts, COUNT(*) AS stocks");
        for (int days : BREADTH_AVERAGES) {
            sql.append(",\n         SUM(n").append(days).append(" = ").append(days).append(" AND ROUND(close - sma")
                    .append(days).append(", 6) > 0) AS above").append(days)
                    .append(", SUM(n").append(days).append(" = ").append(days).append(" AND ROUND(close - sma")
                    .append(days).append(", 6) < 0) AS below").append(days)
                    .append(", SUM(n").append(days).append(" = ").append(days).append(") AS counted").append(days);
        }
        sql.append("\n  FROM averaged\n  GROUP BY ").append(key).append("session_date\n)\nINSERT INTO ")
                .append(byIndex ? "index_breadth (index_name, " : "market_breadth (")
                .append("session_date, sma_days, above, below, counted, stocks, ts_epoch, computed_at)\n");
        List<String> selects = new ArrayList<>();
        for (int days : BREADTH_AVERAGES) {
            selects.add("SELECT " + key + "session_date, " + days + ", above" + days + ", below" + days + ", counted"
                    + days + ", stocks, ts, ? FROM days WHERE counted" + days + " > 0");
        }
        sql.append(String.join("\nUNION ALL\n", selects));
        return sql.toString();
    }

    /**
     * Fills {@code market_session} from every stock's daily bars in one pass, each bar beside its stock's previous close
     * and the highest high and lowest low of the 364 days before it (a stock counts for highs and lows once its first
     * bar is 364 days behind). A comparison with a price missing counts as neither. A move of 2% or 5% is the change
     * against the previous close in percent, to six places, so one of exactly 2% (a stock that hit a 2% band) counts.
     * The schema's own first fill (v41) runs the same statement, so a change of its columns moves that fill to the
     * migration that adds them.
     *
     * @param segment     the segment's name, quoted, or a parameter's {@code ?}
     * @param computedAt  the time to stamp each row with: a number, an expression, or {@code ?}
     */
    public static String sessionsInsert(String segment, String computedAt) {
        return sessionsInsert(segment, computedAt, false);
    }

    /**
     * The sessions insert: over every stock into {@code market_session}, or with {@code byIndex} over each index's
     * members (a stock in two indices counted in each) into {@code index_session}.
     */
    static String sessionsInsert(String segment, String computedAt, boolean byIndex) {
        String scope = byIndex ? "m.index_name, " : "";
        String key = byIndex ? "index_name, " : "";
        String members = byIndex ? "\n                  JOIN index_member m ON m.symbol = i.symbol AND m.exchange = i.exchange" : "";
        String partition = byIndex ? "m.index_name, b.instrument_id" : "b.instrument_id";
        return """
                INSERT INTO %s (%ssession_date, ts_epoch, advances, declines, unchanged, compared, up_2pct,
                                            down_2pct, up_5pct, down_5pct, new_highs, new_lows, year_counted,
                                            computed_at)
                WITH bars AS (
                  SELECT %sb.session_date, b.ts_epoch, b.high, b.low, b.close, julianday(b.session_date) AS day,
                         julianday(MIN(b.session_date) OVER (PARTITION BY %s)) AS first_day,
                         LAG(b.close) OVER (PARTITION BY %s ORDER BY b.session_date) AS previous,
                         MAX(b.high) OVER last_year AS year_high, MIN(b.low) OVER last_year AS year_low
                  FROM daily_bar b
                  JOIN instrument i ON i.id = b.instrument_id AND i.segment = %s%s
                  WINDOW last_year AS (PARTITION BY %s ORDER BY julianday(b.session_date)
                                       RANGE BETWEEN 364 PRECEDING AND 1 PRECEDING)
                )
                SELECT %ssession_date, MIN(ts_epoch),
                       COALESCE(SUM(previous IS NOT NULL AND close > previous), 0),
                       COALESCE(SUM(previous IS NOT NULL AND close < previous), 0),
                       COALESCE(SUM(previous IS NOT NULL AND close = previous), 0),
                       COALESCE(SUM(previous IS NOT NULL), 0),
                       COALESCE(SUM(previous > 0 AND ROUND(100.0 * (close - previous) / previous, 6) >= 2), 0),
                       COALESCE(SUM(previous > 0 AND ROUND(100.0 * (close - previous) / previous, 6) <= -2), 0),
                       COALESCE(SUM(previous > 0 AND ROUND(100.0 * (close - previous) / previous, 6) >= 5), 0),
                       COALESCE(SUM(previous > 0 AND ROUND(100.0 * (close - previous) / previous, 6) <= -5), 0),
                       COALESCE(SUM(day - first_day >= 364 AND high > year_high), 0),
                       COALESCE(SUM(day - first_day >= 364 AND low < year_low), 0),
                       COALESCE(SUM(day - first_day >= 364), 0), %s
                FROM bars
                GROUP BY %ssession_date""".formatted(byIndex ? "index_session" : "market_session", key, scope,
                partition, partition, segment, members, partition, key, computedAt, key);
    }

    @Override
    public int rebuildSessions(String segment, long nowEpoch) {
        int[] written = {0};
        database.inTransaction(connection -> {
            for (String table : List.of("market_session", "index_session")) {
                try (PreparedStatement delete = connection.prepareStatement("DELETE FROM " + table)) {
                    delete.executeUpdate();
                }
            }
            for (boolean byIndex : new boolean[]{false, true}) {
                try (PreparedStatement insert = connection.prepareStatement(sessionsInsert("?", "?", byIndex))) {
                    insert.setString(1, segment);
                    insert.setLong(2, nowEpoch);
                    int rows = insert.executeUpdate();
                    if (!byIndex) {
                        written[0] = rows;
                    }
                }
            }
        });
        return written[0];
    }

    @Override
    public int rebuildHighsLows(String segment, long nowEpoch) {
        Map<Long, List<String>> indices = database.read(connection -> {
            Map<Long, List<String>> found = new HashMap<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT DISTINCT i.id, m.index_name
                    FROM index_member m
                    JOIN instrument i ON i.symbol = m.symbol AND i.exchange = m.exchange AND i.segment = ?""")) {
                statement.setString(1, segment);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        found.computeIfAbsent(rs.getLong(1), id -> new ArrayList<>()).add(rs.getString(2));
                    }
                }
            }
            return found;
        });
        // scope -> months -> session -> {highs, lows, counted}
        Map<String, Map<Integer, Map<LocalDate, int[]>>> counts = new TreeMap<>();
        Map<Integer, List<Object[]>> latestMarks = new TreeMap<>();
        database.read(connection -> {
            LocalDate last = null;
            Map<Long, Map<Integer, NewHighsLows.Mark>> lastMarks = new HashMap<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT b.instrument_id, b.session_date, b.high, b.low
                    FROM daily_bar b
                    JOIN instrument i ON i.id = b.instrument_id AND i.segment = ?
                    ORDER BY b.instrument_id, b.session_date""")) {
                statement.setString(1, segment);
                try (ResultSet rs = statement.executeQuery()) {
                    long stock = -1;
                    List<NewHighsLows.Bar> bars = new ArrayList<>();
                    boolean more = rs.next();
                    while (more) {
                        long id = rs.getLong(1);
                        if (id != stock && !bars.isEmpty()) {
                            count(stock, bars, indices, counts, lastMarks);
                            bars = new ArrayList<>();
                        }
                        stock = id;
                        LocalDate day = LocalDate.parse(rs.getString(2));
                        last = last == null || day.isAfter(last) ? day : last;
                        bars.add(new NewHighsLows.Bar(day, rs.getObject(3, Double.class),
                                rs.getObject(4, Double.class)));
                        more = rs.next();
                    }
                    if (!bars.isEmpty()) {
                        count(stock, bars, indices, counts, lastMarks);
                    }
                }
            }
            for (Map.Entry<Long, Map<Integer, NewHighsLows.Mark>> stock : lastMarks.entrySet()) {
                for (Map.Entry<Integer, NewHighsLows.Mark> window : stock.getValue().entrySet()) {
                    NewHighsLows.Mark mark = window.getValue();
                    if (mark.date().equals(last) && (mark.newHigh() || mark.newLow())) {
                        latestMarks.computeIfAbsent(window.getKey(), m -> new ArrayList<>())
                                .add(new Object[]{stock.getKey(), mark});
                    }
                }
            }
            return last;
        });
        int[] written = {0};
        database.inTransaction(connection -> {
            for (String table : List.of("high_low_session", "high_low_stock")) {
                try (PreparedStatement delete = connection.prepareStatement("DELETE FROM " + table)) {
                    delete.executeUpdate();
                }
            }
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO high_low_session (scope, months, session_date, new_highs, new_lows, counted, computed_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?)""")) {
                for (var scope : counts.entrySet()) {
                    for (var window : scope.getValue().entrySet()) {
                        for (var day : window.getValue().entrySet()) {
                            insert.setString(1, scope.getKey());
                            insert.setInt(2, window.getKey());
                            insert.setString(3, day.getKey().toString());
                            insert.setInt(4, day.getValue()[0]);
                            insert.setInt(5, day.getValue()[1]);
                            insert.setInt(6, day.getValue()[2]);
                            insert.setLong(7, nowEpoch);
                            insert.addBatch();
                            written[0]++;
                        }
                    }
                }
                insert.executeBatch();
            }
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO high_low_stock (months, instrument_id, session_date, new_high, new_low, high, low,
                                                window_high, window_low, computed_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")) {
                for (var window : latestMarks.entrySet()) {
                    for (Object[] row : window.getValue()) {
                        NewHighsLows.Mark mark = (NewHighsLows.Mark) row[1];
                        insert.setInt(1, window.getKey());
                        insert.setLong(2, (Long) row[0]);
                        insert.setString(3, mark.date().toString());
                        insert.setInt(4, mark.newHigh() ? 1 : 0);
                        insert.setInt(5, mark.newLow() ? 1 : 0);
                        insert.setObject(6, mark.high());
                        insert.setObject(7, mark.low());
                        insert.setObject(8, mark.windowHigh());
                        insert.setObject(9, mark.windowLow());
                        insert.setLong(10, nowEpoch);
                        insert.addBatch();
                    }
                }
                insert.executeBatch();
            }
        });
        return written[0];
    }

    /** Adds one stock's days to the whole market's counts and its indices', and keeps its last day's marks. */
    private static void count(long stock, List<NewHighsLows.Bar> bars, Map<Long, List<String>> indices,
                              Map<String, Map<Integer, Map<LocalDate, int[]>>> counts,
                              Map<Long, Map<Integer, NewHighsLows.Mark>> lastMarks) {
        List<String> scopes = new ArrayList<>();
        scopes.add(WHOLE_MARKET);
        scopes.addAll(indices.getOrDefault(stock, List.of()));
        for (int months : NewHighsLows.WINDOW_MONTHS) {
            List<NewHighsLows.Mark> marks = NewHighsLows.marks(bars, months);
            if (marks.isEmpty()) {
                continue;
            }
            for (String scope : scopes) {
                Map<LocalDate, int[]> days = counts.computeIfAbsent(scope, s -> new TreeMap<>())
                        .computeIfAbsent(months, m -> new TreeMap<>());
                for (NewHighsLows.Mark mark : marks) {
                    int[] day = days.computeIfAbsent(mark.date(), d -> new int[3]);
                    day[0] += mark.newHigh() ? 1 : 0;
                    day[1] += mark.newLow() ? 1 : 0;
                    day[2]++;
                }
            }
            lastMarks.computeIfAbsent(stock, s -> new HashMap<>()).put(months, marks.getLast());
        }
    }

    @Override
    public void upsertIndexBars(String index, List<IndexBar> bars, long nowEpoch) {
        database.inTransaction(connection -> {
            try (PreparedStatement upsert = connection.prepareStatement("""
                    INSERT OR REPLACE INTO index_bar (index_name, session_date, ts_epoch, open, high, low, close, rsi14,
                                                      fetched_at)
                    VALUES (?,?,?,?,?,?,?,?,?)""")) {
                for (IndexBar bar : bars) {
                    upsert.setString(1, index);
                    upsert.setString(2, bar.date().toString());
                    upsert.setLong(3, bar.tsEpoch());
                    upsert.setDouble(4, bar.open());
                    upsert.setDouble(5, bar.high());
                    upsert.setDouble(6, bar.low());
                    upsert.setDouble(7, bar.close());
                    if (bar.rsi14() == null) {
                        upsert.setNull(8, java.sql.Types.REAL);
                    } else {
                        upsert.setDouble(8, bar.rsi14());
                    }
                    upsert.setLong(9, nowEpoch);
                    upsert.addBatch();
                }
                upsert.executeBatch();
            }
        });
    }

    private static LocalDate date(String text) {
        return text == null ? null : LocalDate.parse(text);
    }
}
