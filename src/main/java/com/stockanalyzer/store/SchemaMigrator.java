package com.stockanalyzer.store;

import com.stockanalyzer.sector.SectorCatalog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Applies versioned DDL in order and records what has been applied. Migrations
 * are append-only: never edit a shipped one, add the next version instead.
 */
public final class SchemaMigrator {

    private static final Logger log = LoggerFactory.getLogger(SchemaMigrator.class);

    private final Database database;

    public SchemaMigrator(Database database) {
        this.database = database;
    }

    public void migrate() {
        migrateTo(Integer.MAX_VALUE);
    }

    /** Applies the migrations up to {@code target} only: a test's way to hold data as an older schema did. */
    public void migrateTo(int target) {
        database.inTransaction(connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.execute("""
                        CREATE TABLE IF NOT EXISTS schema_migration (
                          version INTEGER PRIMARY KEY,
                          applied_at INTEGER NOT NULL
                        )""");
            }
            // Every migration not yet applied, not only those above the newest applied: two branches that each added
            // one can be merged in either order, and the one merged second still runs.
            java.util.Set<Integer> applied = appliedVersions(connection);
            for (Map.Entry<Integer, List<String>> migration : new java.util.TreeMap<>(migrations()).entrySet()) {
                if (applied.contains(migration.getKey()) || migration.getKey() > target) {
                    continue;
                }
                log.info("Applying schema migration v{}", migration.getKey());
                try (Statement statement = connection.createStatement()) {
                    for (String ddl : migration.getValue()) {
                        statement.execute(ddl);
                    }
                }
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO schema_migration (version, applied_at) VALUES (?, ?)")) {
                    insert.setInt(1, migration.getKey());
                    insert.setLong(2, System.currentTimeMillis() / 1000);
                    insert.executeUpdate();
                }
            }
        });
    }

    /** The versions this database has had applied: every one up to the newest, unless two were merged out of order. */
    private java.util.Set<Integer> appliedVersions(Connection connection) throws SQLException {
        java.util.Set<Integer> applied = new java.util.HashSet<>();
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT version FROM schema_migration")) {
            while (rs.next()) {
                applied.add(rs.getInt(1));
            }
        }
        return applied;
    }

    private Map<Integer, List<String>> migrations() {
        Map<Integer, List<String>> all = new LinkedHashMap<>();
        all.put(1, v1());
        all.put(2, v2());
        all.put(3, v3());
        all.put(4, v4());
        all.put(5, v5());
        all.put(6, v6());
        all.put(7, v7());
        all.put(8, v8());
        all.put(9, v9());
        all.put(10, v10());
        all.put(11, v11());
        all.put(12, v12());
        all.put(13, v13());
        all.put(14, v14());
        all.put(15, v15());
        all.put(16, v16());
        all.put(17, v17());
        all.put(18, v18());
        all.put(19, v19());
        all.put(20, v20());
        all.put(21, v21());
        all.put(22, v22());
        all.put(23, v23());
        all.put(24, v24());
        all.put(25, v25());
        all.put(26, v26());
        all.put(27, v27());
        all.put(28, v28());
        all.put(29, v29());
        all.put(30, v30());
        all.put(31, v31());
        all.put(32, v32());
        all.put(33, v33());
        all.put(34, v34());
        all.put(35, v35());
        all.put(36, v36());
        all.put(37, v37());
        all.put(38, v38());
        all.put(39, v39());
        all.put(40, v40());
        all.put(41, v41());
        all.put(42, v42());
        all.put(43, v43());
        all.put(44, v44());
        all.put(45, v45());
        all.put(46, v46());
        all.put(47, v47());
        all.put(48, v48());
        all.put(49, v49());
        all.put(50, v50());
        return all;
    }

    /**
     * v50: why each fill was taken ({@code TradeJournalMain trades review}), for Account Overview: a code, the reason
     * in a few words and the facts behind it, the level it was read against (a pivot, an EMA, the stop or the cost) and
     * the price against it in percent, and for a sell the average cost of the shares it closed. Worked out again for
     * every fill on each run.
     */
    private List<String> v50() {
        return List.of("""
                CREATE TABLE trade_review (
                  trade_id INTEGER PRIMARY KEY REFERENCES trade(id) ON DELETE CASCADE,
                  code TEXT NOT NULL,
                  reason TEXT NOT NULL,
                  detail TEXT,
                  level REAL,
                  vs_level_pct REAL,
                  cost REAL,
                  computed_at INTEGER NOT NULL
                )""");
    }

    /**
     * v49: the Stage 2 scan ({@code Stage2Main}): {@code stage2_run} a row per session read (one only: a session read
     * again replaces its run), and {@code stage2_stock} that session's Stage 2 stocks, in the top 200 by MDT and MDT30
     * with the close at or above the 10-day EMA, the 10 at or above the 20 and the 20 above the 50, with where each
     * stands against its EMAs ({@code signal}) and the EMA that is its pivot. {@code v_stage2_latest} is the latest
     * session's.
     */
    private List<String> v49() {
        return List.of("""
                CREATE TABLE stage2_run (
                  id INTEGER PRIMARY KEY,
                  run_at INTEGER NOT NULL,
                  as_of TEXT NOT NULL UNIQUE,
                  ranked INTEGER NOT NULL,
                  members INTEGER NOT NULL
                )""", """
                CREATE TABLE stage2_stock (
                  run_id INTEGER NOT NULL REFERENCES stage2_run(id),
                  instrument_id INTEGER NOT NULL REFERENCES instrument(id),
                  as_of TEXT NOT NULL,
                  signal TEXT NOT NULL,
                  close REAL NOT NULL,
                  low REAL NOT NULL,
                  ema10 REAL NOT NULL,
                  ema20 REAL NOT NULL,
                  ema50 REAL NOT NULL,
                  pivot_ema INTEGER NOT NULL,
                  pivot REAL NOT NULL,
                  mdt REAL NOT NULL,
                  mdt30 REAL NOT NULL,
                  mdt_rank INTEGER NOT NULL,
                  mdt30_rank INTEGER NOT NULL,
                  PRIMARY KEY (run_id, instrument_id)
                )""", """
                CREATE INDEX stage2_stock_instrument ON stage2_stock (instrument_id, as_of)""", """
                CREATE VIEW v_stage2_latest AS
                SELECT i.symbol AS symbol, s.*, r.run_at, r.ranked
                FROM stage2_stock s
                JOIN stage2_run r ON r.id = s.run_id
                JOIN instrument i ON i.id = s.instrument_id
                WHERE s.run_id = (SELECT id FROM stage2_run ORDER BY as_of DESC LIMIT 1)""");
    }

    /**
     * v48: each company's cash flows a financial year at a time, from the Cash Flows table of its screener.in page, for
     * the Company Details page: cash from operating, investing and financing activity, the year's net change, free cash
     * flow and how much of the operating profit came in as cash (CFO/EBITDA, in percent). Filled as each page is read
     * again, by the daily sweep or a Fetch button, and replaced with the rest of the profile on every read.
     */
    private List<String> v48() {
        return List.of("""
                CREATE TABLE company_cash_flow (
                  instrument_id INTEGER NOT NULL REFERENCES instrument(id),
                  period TEXT NOT NULL,
                  operating REAL,
                  investing REAL,
                  financing REAL,
                  net REAL,
                  free REAL,
                  cfo_ebitda REAL,
                  PRIMARY KEY (instrument_id, period)
                ) WITHOUT ROWID""");
    }

    /**
     * v47: the stops the evening works out for the held shares, beside the sell GTTs each account has set at Groww, so the
     * Watchlist page can show which stops still need setting or changing in the Groww app. {@code stop_suggestion} keeps
     * each evening's stop for every held stock ({@code StopLossMain suggest}, which before only printed and notified
     * them), with the trigger and limit price to set for it; {@code gtt_reading} is each account's active GTTs as Groww
     * listed them in the last good reading ({@code StopLossMain gtts}), and {@code gtt_read} when each account was last
     * read and whether that worked.
     */
    private List<String> v47() {
        return List.of("""
                CREATE TABLE stop_suggestion (
                  profile TEXT NOT NULL,
                  symbol TEXT NOT NULL,
                  session_date TEXT NOT NULL,
                  next_session TEXT NOT NULL,
                  quantity REAL NOT NULL,
                  close REAL NOT NULL,
                  stop REAL NOT NULL,
                  trigger_price REAL NOT NULL,
                  limit_price REAL NOT NULL,
                  basis TEXT NOT NULL,
                  computed_at INTEGER NOT NULL,
                  PRIMARY KEY (profile, symbol, session_date)
                ) WITHOUT ROWID""", """
                CREATE TABLE gtt_reading (
                  profile TEXT NOT NULL,
                  smart_order_id TEXT NOT NULL,
                  symbol TEXT NOT NULL,
                  exchange TEXT,
                  quantity INTEGER NOT NULL,
                  trigger_price REAL NOT NULL,
                  trigger_direction TEXT NOT NULL,
                  transaction_type TEXT NOT NULL,
                  order_type TEXT,
                  limit_price REAL,
                  created_at TEXT,
                  updated_at TEXT,
                  expire_at TEXT,
                  read_at INTEGER NOT NULL,
                  PRIMARY KEY (profile, smart_order_id)
                ) WITHOUT ROWID""", """
                CREATE TABLE gtt_read (
                  profile TEXT PRIMARY KEY,
                  attempted_at INTEGER NOT NULL,
                  read_at INTEGER,
                  gtts INTEGER,
                  problem TEXT
                ) WITHOUT ROWID""");
    }

    /**
     * v46: Market Watch's new highs and lows over the windows its time picker offers (3, 6 and 12 months), stored by the
     * evening batch so the page reads them rather than working them out from every stock's bars on each load:
     * {@code high_low_session}, a row a session for the whole market and each index; {@code high_low_stock}, the stocks
     * that made a new high or low on the latest session, for the page's list. Filled by {@code CanSlimMain marketwatch}.
     */
    private List<String> v46() {
        return List.of("""
                CREATE TABLE high_low_session (
                  scope TEXT NOT NULL,
                  months INTEGER NOT NULL,
                  session_date TEXT NOT NULL,
                  new_highs INTEGER NOT NULL,
                  new_lows INTEGER NOT NULL,
                  counted INTEGER NOT NULL,
                  computed_at INTEGER NOT NULL,
                  PRIMARY KEY (scope, months, session_date)
                ) WITHOUT ROWID""", """
                CREATE TABLE high_low_stock (
                  months INTEGER NOT NULL,
                  instrument_id INTEGER NOT NULL,
                  session_date TEXT NOT NULL,
                  new_high INTEGER NOT NULL,
                  new_low INTEGER NOT NULL,
                  high REAL,
                  low REAL,
                  window_high REAL,
                  window_low REAL,
                  computed_at INTEGER NOT NULL,
                  PRIMARY KEY (months, instrument_id)
                ) WITHOUT ROWID""");
    }

    /**
     * v45: Market Watch's counts for each index in {@code index_member} beside the whole market's, so the page can chart an
     * index picked instead: {@code index_breadth} like {@code market_breadth}, {@code index_session} like
     * {@code market_session} (both rebuilt each evening from the members' daily bars), and {@code index_live_breadth}
     * like {@code live_breadth} (a row an index a minute, from the minute's prices). The {@code v_scoped_*} views put the
     * whole market's rows and the indices' together under {@code scope}: {@code 'Whole Market'} or the index's name.
     */
    private List<String> v45() {
        return List.of("""
                CREATE TABLE index_breadth (
                  index_name TEXT NOT NULL,
                  session_date TEXT NOT NULL,
                  sma_days INTEGER NOT NULL,
                  above INTEGER NOT NULL,
                  below INTEGER NOT NULL,
                  counted INTEGER NOT NULL,
                  stocks INTEGER NOT NULL,
                  ts_epoch INTEGER NOT NULL,
                  computed_at INTEGER NOT NULL,
                  PRIMARY KEY (index_name, session_date, sma_days)
                ) WITHOUT ROWID""", """
                CREATE TABLE index_session (
                  index_name TEXT NOT NULL,
                  session_date TEXT NOT NULL,
                  ts_epoch INTEGER NOT NULL,
                  advances INTEGER NOT NULL,
                  declines INTEGER NOT NULL,
                  unchanged INTEGER NOT NULL,
                  compared INTEGER NOT NULL,
                  up_2pct INTEGER NOT NULL,
                  down_2pct INTEGER NOT NULL,
                  up_5pct INTEGER NOT NULL,
                  down_5pct INTEGER NOT NULL,
                  new_highs INTEGER NOT NULL,
                  new_lows INTEGER NOT NULL,
                  year_counted INTEGER NOT NULL,
                  computed_at INTEGER NOT NULL,
                  PRIMARY KEY (index_name, session_date)
                ) WITHOUT ROWID""", """
                CREATE TABLE index_live_breadth (
                  index_name TEXT NOT NULL,
                  ts_epoch INTEGER NOT NULL,
                  session_date TEXT NOT NULL,
                  above INTEGER NOT NULL,
                  below INTEGER NOT NULL,
                  unchanged INTEGER NOT NULL,
                  counted INTEGER NOT NULL,
                  asked INTEGER NOT NULL,
                  up_2pct INTEGER NOT NULL,
                  down_2pct INTEGER NOT NULL,
                  up_5pct INTEGER NOT NULL,
                  down_5pct INTEGER NOT NULL,
                  recorded_at INTEGER NOT NULL,
                  PRIMARY KEY (index_name, ts_epoch)
                ) WITHOUT ROWID""", """
                CREATE VIEW v_scoped_breadth AS
                SELECT 'Whole Market' AS scope, session_date, sma_days, above, below, counted, stocks, ts_epoch
                FROM market_breadth
                UNION ALL
                SELECT index_name, session_date, sma_days, above, below, counted, stocks, ts_epoch
                FROM index_breadth""", """
                CREATE VIEW v_scoped_session AS
                SELECT 'Whole Market' AS scope, session_date, ts_epoch, advances, declines, unchanged, compared, up_2pct,
                       down_2pct, up_5pct, down_5pct, new_highs, new_lows, year_counted
                FROM market_session
                UNION ALL
                SELECT index_name, session_date, ts_epoch, advances, declines, unchanged, compared, up_2pct, down_2pct,
                       up_5pct, down_5pct, new_highs, new_lows, year_counted
                FROM index_session""", """
                CREATE VIEW v_scoped_live_breadth AS
                SELECT 'Whole Market' AS scope, ts_epoch, session_date, above, below, unchanged, counted, up_2pct,
                       down_2pct, up_5pct, down_5pct
                FROM live_breadth
                UNION ALL
                SELECT index_name, ts_epoch, session_date, above, below, unchanged, counted, up_2pct, down_2pct, up_5pct,
                       down_5pct
                FROM index_live_breadth""");
    }

    /**
     * v44: the shape of a CAN SLIM base (flat base, double bottom, or base), which decides its pivot: a double bottom's is
     * the W's middle peak. {@code canslim_score.base_pattern} is the shape of the base a score's pivot comes from (the
     * one broken out of, once there is a breakout); a base's box keeps its high as its top and gains its shape and that
     * buy point. Rows written before stay null until the next scan or {@code CanSlimMain bases}.
     */
    private List<String> v44() {
        return List.of(
                "ALTER TABLE canslim_score ADD COLUMN base_pattern TEXT",
                "ALTER TABLE canslim_base ADD COLUMN pattern TEXT",
                "ALTER TABLE canslim_base ADD COLUMN buy_point REAL",
                "DROP VIEW v_canslim_base", """
                CREATE VIEW v_canslim_base AS
                SELECT i.symbol AS symbol, b.pivot_date, b.end_date, b.kind, b.pivot, b.low, b.depth_pct, b.sessions, b.seq,
                       b.pattern, b.buy_point
                FROM canslim_base b
                JOIN instrument i ON i.id = b.instrument_id""");
    }

    /**
     * v43: for the Setups page, a row per stock that the nightly scans read, replaced by each run. {@code stock_rs} is
     * every stock the CAN SLIM market scan ranked, with its RS rating (the scan stores a score only for the stocks it
     * reads the earnings of); {@code stock_ema} is every stock the Wedge Pop scan read, with its 10-, 20-, 50- and 200-day
     * EMAs of the close as of its latest bar (null with fewer bars than the average's length).
     */
    private List<String> v43() {
        return List.of("""
                CREATE TABLE stock_rs (
                  instrument_id INTEGER PRIMARY KEY REFERENCES instrument(id),
                  run_id INTEGER NOT NULL,
                  as_of TEXT,
                  rs_rating INTEGER NOT NULL,
                  weighted_return REAL NOT NULL
                ) WITHOUT ROWID""", """
                CREATE TABLE stock_ema (
                  instrument_id INTEGER PRIMARY KEY REFERENCES instrument(id),
                  as_of TEXT NOT NULL,
                  close REAL NOT NULL,
                  ema10 REAL,
                  ema20 REAL,
                  ema50 REAL,
                  ema200 REAL
                ) WITHOUT ROWID""");
    }

    /**
     * v42: the Wedge Pop scan ({@code WedgePopMain}): {@code wedge_pop_run} a row per run, {@code wedge_pop_signal} each
     * run's stocks with something to show (near a pivot, popped, in the buy range, a sell signal), and {@code wedge_pop}
     * every pop found in the bars held, replaced by each run, for the marks on the page's chart.
     */
    private List<String> v42() {
        return List.of("""
                CREATE TABLE wedge_pop_run (
                  id INTEGER PRIMARY KEY,
                  run_at INTEGER NOT NULL,
                  as_of TEXT,
                  scanned INTEGER NOT NULL
                )""", """
                CREATE TABLE wedge_pop_signal (
                  run_id INTEGER NOT NULL REFERENCES wedge_pop_run(id) ON DELETE CASCADE,
                  instrument_id INTEGER NOT NULL REFERENCES instrument(id),
                  signal TEXT NOT NULL,
                  recent_pop INTEGER NOT NULL,
                  as_of TEXT NOT NULL,
                  close REAL NOT NULL,
                  ema10 REAL,
                  ema20 REAL,
                  low_date TEXT,
                  low REAL,
                  pivot_date TEXT,
                  pivot REAL,
                  top_date TEXT,
                  expected_top REAL,
                  pop_date TEXT,
                  pop_close REAL,
                  stop REAL,
                  volume_ratio REAL,
                  gap INTEGER,
                  end_date TEXT,
                  reason TEXT NOT NULL,
                  PRIMARY KEY (run_id, instrument_id)
                )""", """
                CREATE TABLE wedge_pop (
                  instrument_id INTEGER NOT NULL REFERENCES instrument(id),
                  pop_date TEXT NOT NULL,
                  low_date TEXT NOT NULL,
                  low REAL NOT NULL,
                  pivot_date TEXT NOT NULL,
                  pivot REAL NOT NULL,
                  top_date TEXT NOT NULL,
                  expected_top REAL NOT NULL,
                  pop_close REAL NOT NULL,
                  stop REAL NOT NULL,
                  volume_ratio REAL NOT NULL,
                  gap INTEGER NOT NULL,
                  end_date TEXT,
                  end_reason TEXT,
                  PRIMARY KEY (instrument_id, pop_date)
                ) WITHOUT ROWID""", """
                CREATE VIEW v_wedge_pop_latest AS
                SELECT i.symbol AS symbol, s.*, r.run_at
                FROM wedge_pop_signal s
                JOIN wedge_pop_run r ON r.id = s.run_id
                JOIN instrument i ON i.id = s.instrument_id
                WHERE s.run_id = (SELECT MAX(id) FROM wedge_pop_run)""");
    }

    /**
     * v41: how many stocks moved 2% and 5% or more each way against their previous close, beside the advances and
     * declines: {@code market_session} a session from the daily bars (made again now, from the bars held, as Market
     * Watch's evening step makes it), and {@code live_breadth} a minute of the session under way (null in the readings
     * taken before). {@code live_price} keeps each stock's latest price of the session under way beside its previous
     * close, for Market Watch's moves by sector and industry before the evening batch has the day's bars.
     */
    private List<String> v41() {
        List<String> ddl = new java.util.ArrayList<>();
        for (String column : List.of("up_2pct", "down_2pct", "up_5pct", "down_5pct")) {
            ddl.add("ALTER TABLE market_session ADD COLUMN " + column + " INTEGER NOT NULL DEFAULT 0");
        }
        ddl.add("DELETE FROM market_session");
        ddl.add(com.stockanalyzer.store.jdbc.SqliteMarketWatchRepository.sessionsInsert("'CASH'",
                "CAST(strftime('%s', 'now') AS INTEGER)"));
        for (String column : List.of("up_2pct", "down_2pct", "up_5pct", "down_5pct")) {
            ddl.add("ALTER TABLE live_breadth ADD COLUMN " + column + " INTEGER");
        }
        ddl.add("""
                CREATE TABLE live_price (
                  exchange TEXT NOT NULL,
                  symbol TEXT NOT NULL,
                  session_date TEXT NOT NULL,
                  ts_epoch INTEGER NOT NULL,
                  price REAL NOT NULL,
                  previous_close REAL NOT NULL,
                  PRIMARY KEY (exchange, symbol)
                ) WITHOUT ROWID""");
        return ddl;
    }

    /**
     * v40: BSE's announcements beside NSE's. {@code nse_announcement} becomes {@code announcement}, each filing with the
     * exchange whose feed it came from ({@code exchange}, NSE for every one held) and, for a BSE filing that is a copy of
     * an NSE one, that filing's id ({@code same_as}), so the page lists it once; the log of reads becomes
     * {@code announcement_read}, a read per exchange; and BSE's equity shares from Groww's instrument list
     * ({@code bse_listed_company}) turn a BSE filing's scrip code into a symbol.
     */
    private List<String> v40() {
        return List.of(
                "ALTER TABLE nse_announcement RENAME TO announcement",
                "ALTER TABLE announcement ADD COLUMN exchange TEXT NOT NULL DEFAULT 'NSE'",
                "ALTER TABLE announcement ADD COLUMN same_as TEXT",
                "DROP INDEX nse_announcement_time",
                "DROP INDEX nse_announcement_symbol",
                "CREATE INDEX announcement_time ON announcement(announced_at)",
                "CREATE INDEX announcement_symbol ON announcement(symbol, announced_at)",
                "CREATE INDEX announcement_same_as ON announcement(same_as) WHERE same_as IS NOT NULL", """
                CREATE TABLE announcement_read (
                  exchange TEXT NOT NULL,
                  read_at INTEGER NOT NULL,
                  in_feed INTEGER NOT NULL,
                  kept INTEGER NOT NULL,
                  added INTEGER NOT NULL,
                  oldest_at INTEGER,
                  newest_at INTEGER,
                  PRIMARY KEY (exchange, read_at)
                ) WITHOUT ROWID""", """
                INSERT INTO announcement_read (exchange, read_at, in_feed, kept, added, oldest_at, newest_at)
                SELECT 'NSE', read_at, in_feed, kept, added, oldest_at, newest_at FROM nse_announcement_read""",
                "DROP TABLE nse_announcement_read", """
                CREATE TABLE bse_listed_company (
                  scrip_code TEXT PRIMARY KEY,
                  symbol TEXT NOT NULL,
                  name TEXT,
                  isin TEXT NOT NULL,
                  series TEXT,
                  nse_symbol TEXT,
                  fetched_at INTEGER NOT NULL
                ) WITHOUT ROWID""");
    }

    /**
     * v39: {@code v_held_now}, what each account holds now, one row per account and stock. It starts from the account's
     * latest holdings reading from Groww (the {@code account_holding} rows of its latest broker {@code account_balance}
     * day) and adds the account's fills on or after that day: a reading never includes the trades of its own day, as
     * Groww moves a delivery buy into the holdings, and a sale out of them, the day after. An intraday (MIS) buy still
     * open counts too; once squared off it nets to nothing. The average cost is the reading's, with any delivery (CNC)
     * bought since averaged in; a stock held only intraday has the average of its buys. A stock netting to nothing or
     * less is left out. The fills alone are no record of holdings: they start when the journal does and miss any day
     * nobody imported, so a stock bought before then or sold during a gap would be held or short for good.
     */
    private List<String> v39() {
        return List.of("""
                CREATE VIEW v_held_now AS
                WITH reading AS (
                  SELECT profile, MAX(session_date) AS day
                  FROM account_balance
                  WHERE source = 'broker'
                  GROUP BY profile
                ),
                held AS (
                  SELECT h.profile, h.symbol, h.quantity, h.average_price
                  FROM account_holding h
                  JOIN reading r ON r.profile = h.profile AND h.session_date = r.day
                ),
                since AS (
                  SELECT t.profile, i.symbol,
                         SUM(CASE WHEN t.side = 'BUY' THEN t.quantity ELSE -t.quantity END) AS net,
                         SUM(CASE WHEN t.side = 'BUY' AND t.product = 'CNC' THEN t.quantity ELSE 0 END) AS cnc_bought,
                         SUM(CASE WHEN t.side = 'BUY' AND t.product = 'CNC' THEN t.quantity * t.price ELSE 0 END)
                           AS cnc_spent,
                         SUM(CASE WHEN t.side = 'BUY' THEN t.quantity ELSE 0 END) AS bought,
                         SUM(CASE WHEN t.side = 'BUY' THEN t.quantity * t.price ELSE 0 END) AS spent
                  FROM trade t
                  JOIN instrument i ON i.id = t.instrument_id
                  JOIN reading r ON r.profile = t.profile AND t.session_date >= r.day
                  GROUP BY t.profile, i.symbol
                ),
                stocks AS (
                  SELECT profile, symbol FROM held
                  UNION
                  SELECT profile, symbol FROM since
                )
                SELECT k.profile, k.symbol,
                       COALESCE(h.quantity, 0) + COALESCE(s.net, 0) AS quantity,
                       CASE WHEN COALESCE(h.quantity, 0) + COALESCE(s.cnc_bought, 0) > 0
                            THEN (COALESCE(h.quantity * h.average_price, 0) + COALESCE(s.cnc_spent, 0))
                                 / (COALESCE(h.quantity, 0) + COALESCE(s.cnc_bought, 0))
                            ELSE s.spent / s.bought END AS average_cost,
                       r.day AS reading_day
                FROM stocks k
                JOIN reading r ON r.profile = k.profile
                LEFT JOIN held h ON h.profile = k.profile AND h.symbol = k.symbol
                LEFT JOIN since s ON s.profile = k.profile AND s.symbol = k.symbol
                WHERE COALESCE(h.quantity, 0) + COALESCE(s.net, 0) > 0""");
    }

    /**
     * v36: NSE's industry classification of each NSE-listed stock, from its quote page ({@code nse_industry}: the four
     * levels as NSE names them, the catalog's code for its sector, and when it was asked; a stock NSE has none for is
     * kept with the levels null, so it is not asked again until it is due). {@code v_instrument_sector} takes NSE's
     * sector first and screener.in's when NSE has none.
     */
    private List<String> v36() {
        return List.of("""
                CREATE TABLE nse_industry (
                  instrument_id INTEGER PRIMARY KEY REFERENCES instrument(id),
                  macro TEXT,
                  sector TEXT,
                  industry TEXT,
                  basic_industry TEXT,
                  sector_code TEXT REFERENCES sector(code),
                  fetched_at INTEGER NOT NULL
                )""", "DROP VIEW v_instrument_sector", """
                CREATE VIEW v_instrument_sector AS
                SELECT i.id AS instrument_id, i.symbol AS symbol, s.code AS sector_code,
                       COALESCE(s.name, 'Unclassified') AS sector
                FROM instrument i
                LEFT JOIN nse_industry n ON n.instrument_id = i.id
                LEFT JOIN company_profile p ON p.instrument_id = i.id
                LEFT JOIN sector s ON s.code = COALESCE(n.sector_code, p.sector_code)""");
    }

    /**
     * v37: NSE's corporate announcements ({@code nse_announcement}: each filing with NSE's subject, its one line, its
     * summary where NSE gives one, the document's link, and its green or red mark with the reason for it), and when each
     * day's list was last read ({@code nse_announcement_day}), so a run can tell which days still need reading.
     */
    private List<String> v37() {
        return List.of("""
                CREATE TABLE nse_announcement (
                  seq_id TEXT PRIMARY KEY,
                  symbol TEXT NOT NULL,
                  company TEXT,
                  isin TEXT,
                  category TEXT NOT NULL,
                  announced_at INTEGER NOT NULL,
                  day TEXT NOT NULL,
                  one_liner TEXT,
                  summary TEXT,
                  file_url TEXT,
                  file_size TEXT,
                  marker INTEGER NOT NULL,
                  marker_reason TEXT,
                  fetched_at INTEGER NOT NULL
                ) WITHOUT ROWID""",
                "CREATE INDEX nse_announcement_time ON nse_announcement(announced_at)",
                "CREATE INDEX nse_announcement_symbol ON nse_announcement(symbol, announced_at)", """
                CREATE TABLE nse_announcement_day (
                  day TEXT PRIMARY KEY,
                  read_at INTEGER NOT NULL,
                  announcements INTEGER NOT NULL
                ) WITHOUT ROWID""");
    }

    /**
     * v38: nothing read from NSE's website any more, only its download files and feeds, which NSE publishes for that.
     * NSE's industry classification goes ({@code nse_industry}, never filled), and {@code v_instrument_sector} is
     * screener.in's again, as in v34. The announcements come from NSE's RSS feed, which gives no number of NSE's for a
     * filing, no summary and no symbol, so v37's empty tables are replaced: {@code nse_announcement} keyed by a digest of
     * the item, with NSE's line and a symbol that may wait for the next read of NSE's lists of listed companies
     * ({@code nse_listed_company}); and a log of the feed's reads ({@code nse_announcement_read}), with the oldest and
     * newest item each read saw, which shows whether reads come often enough to miss nothing.
     */
    private List<String> v38() {
        return List.of("DROP VIEW v_instrument_sector", """
                CREATE VIEW v_instrument_sector AS
                SELECT i.id AS instrument_id, i.symbol AS symbol, s.code AS sector_code,
                       COALESCE(s.name, 'Unclassified') AS sector
                FROM instrument i
                LEFT JOIN company_profile p ON p.instrument_id = i.id
                LEFT JOIN sector s ON s.code = p.sector_code""",
                "DROP TABLE nse_industry",
                "DROP TABLE nse_announcement",
                "DROP TABLE nse_announcement_day", """
                CREATE TABLE nse_announcement (
                  id TEXT PRIMARY KEY,
                  symbol TEXT,
                  company TEXT NOT NULL,
                  category TEXT NOT NULL,
                  announced_at INTEGER NOT NULL,
                  text TEXT,
                  file_url TEXT,
                  marker INTEGER NOT NULL,
                  marker_reason TEXT,
                  fetched_at INTEGER NOT NULL
                ) WITHOUT ROWID""",
                "CREATE INDEX nse_announcement_time ON nse_announcement(announced_at)",
                "CREATE INDEX nse_announcement_symbol ON nse_announcement(symbol, announced_at)", """
                CREATE TABLE nse_announcement_read (
                  read_at INTEGER PRIMARY KEY,
                  in_feed INTEGER NOT NULL,
                  kept INTEGER NOT NULL,
                  added INTEGER NOT NULL,
                  oldest_at INTEGER,
                  newest_at INTEGER
                )""", """
                CREATE TABLE nse_listed_company (
                  symbol TEXT PRIMARY KEY,
                  name TEXT NOT NULL,
                  series TEXT,
                  isin TEXT,
                  board TEXT NOT NULL,
                  fetched_at INTEGER NOT NULL
                ) WITHOUT ROWID""");
    }

    /**
     * v35: the whole market a session, for Market Watch's charts to read as it is instead of every stock's bars each time
     * the page loads: how many stocks closed above, below and at their previous close ({@code compared} had one) and how
     * many made a new 52-week high and low ({@code year_counted} had a year of bars). Market Watch's evening step makes
     * it again with the breadth. The first fill from the bars held is v41's: the statement fills columns v41 adds.
     */
    private List<String> v35() {
        return List.of("""
                CREATE TABLE market_session (
                  session_date TEXT PRIMARY KEY,
                  ts_epoch INTEGER NOT NULL,
                  advances INTEGER NOT NULL,
                  declines INTEGER NOT NULL,
                  unchanged INTEGER NOT NULL,
                  compared INTEGER NOT NULL,
                  new_highs INTEGER NOT NULL,
                  new_lows INTEGER NOT NULL,
                  year_counted INTEGER NOT NULL,
                  computed_at INTEGER NOT NULL
                ) WITHOUT ROWID""");
    }

    /**
     * v34: the sector a company is in, for the CAN SLIM filter and the Institutional Investment page's flows by sector.
     * {@code sector} holds the NSE's 22 sectors under screener.in's codes (IN0101 and so on) and {@code sector_industry}
     * the industries each holds, the deepest level of a company's classification, both from {@code sector-industries.csv}
     * ({@link SectorCatalog}). {@code company_profile.sector_code} is worked out from the classification when a page is
     * read and is filled now for the profiles held; a company with none is Unclassified in {@code v_instrument_sector},
     * which has a row for every instrument.
     */
    private List<String> v34() {
        SectorCatalog catalog = SectorCatalog.standard();
        List<String> ddl = new ArrayList<>();
        ddl.add("CREATE TABLE sector (code TEXT PRIMARY KEY, name TEXT NOT NULL UNIQUE) WITHOUT ROWID");
        ddl.add("CREATE TABLE sector_industry (industry TEXT PRIMARY KEY, "
                + "sector_code TEXT NOT NULL REFERENCES sector(code)) WITHOUT ROWID");
        for (SectorCatalog.Sector sector : catalog.sectors()) {
            ddl.add("INSERT INTO sector (code, name) VALUES (" + quote(sector.code()) + ", " + quote(sector.name()) + ")");
        }
        for (SectorCatalog.Industry industry : catalog.industries()) {
            ddl.add("INSERT INTO sector_industry (industry, sector_code) VALUES (" + quote(industry.name()) + ", "
                    + quote(industry.sectorCode()) + ")");
        }
        ddl.add("ALTER TABLE company_profile ADD COLUMN sector_code TEXT");
        ddl.add("""
                UPDATE company_profile SET sector_code = (
                  SELECT si.sector_code FROM sector_industry si
                  WHERE company_profile.classification = si.industry
                     OR substr(company_profile.classification, -(length(si.industry) + 2)) = '\u203a ' || si.industry)""");
        ddl.add("""
                CREATE VIEW v_instrument_sector AS
                SELECT i.id AS instrument_id, i.symbol AS symbol, s.code AS sector_code,
                       COALESCE(s.name, 'Unclassified') AS sector
                FROM instrument i
                LEFT JOIN company_profile p ON p.instrument_id = i.id
                LEFT JOIN sector s ON s.code = p.sector_code""");
        return ddl;
    }

    private static String quote(String text) {
        return "'" + text.replace("'", "''") + "'";
    }

    /**
     * v33: the whole market's advances and declines while the session is on, read by the market-day daemon
     * ({@code LiveAdvanceDecline}): at each minute of a reading, how many stocks were above, below and at the previous
     * session's close ({@code counted} of the {@code asked} with a close that day had a price). Only the latest few
     * sessions are kept; the daily chart counts a day from its bars once the evening batch has them.
     */
    private List<String> v33() {
        return List.of("""
                CREATE TABLE live_breadth (
                  ts_epoch INTEGER PRIMARY KEY,
                  session_date TEXT NOT NULL,
                  above INTEGER NOT NULL,
                  below INTEGER NOT NULL,
                  unchanged INTEGER NOT NULL,
                  counted INTEGER NOT NULL,
                  asked INTEGER NOT NULL,
                  recorded_at INTEGER NOT NULL
                )""", "CREATE INDEX live_breadth_session ON live_breadth(session_date)");
    }

    /**
     * v32: the pivot a stock closed through on volume short of the breakout bar, which the scan now keeps beside its
     * score ({@code cleared_pivot}, the session it did so in {@code cleared_date}, that session's volume over the 50-day
     * average in {@code cleared_volume_ratio}); all null when there is none. {@code v_canslim_latest} is made again so
     * its {@code s.*} lists the new columns.
     */
    private List<String> v32() {
        return List.of(
                "ALTER TABLE canslim_score ADD COLUMN cleared_pivot REAL",
                "ALTER TABLE canslim_score ADD COLUMN cleared_date TEXT",
                "ALTER TABLE canslim_score ADD COLUMN cleared_volume_ratio REAL",
                "DROP VIEW v_canslim_latest",
                """
                CREATE VIEW v_canslim_latest AS
                SELECT i.symbol AS symbol, s.*, r.run_at, r.market_state
                FROM canslim_score s
                JOIN canslim_run r ON r.id = s.run_id
                JOIN instrument i  ON i.id = s.instrument_id
                WHERE s.run_id = (SELECT MAX(id) FROM canslim_run)""");
    }

    /**
     * v31: the bases the CAN SLIM chart draws as boxes, kept by the scan ({@code CanSlimMain bases} writes them again from
     * the bars held). One row a base: from the bar of its pivot to the day it ended, between the pivot and the lowest low
     * inside it. {@code kind} is BREAKOUT for a base a breakout cleared and CURRENT for the one the stock is in now;
     * {@code seq} numbers a stock's bases from the oldest, so neighbours can be drawn apart. A stock's rows are replaced
     * together each time its bases are worked out. {@code v_canslim_base} adds the symbol.
     */
    private List<String> v31() {
        return List.of("""
                CREATE TABLE canslim_base (
                  instrument_id INTEGER NOT NULL REFERENCES instrument(id),
                  pivot_date TEXT NOT NULL,
                  end_date TEXT NOT NULL,
                  kind TEXT NOT NULL,
                  pivot REAL NOT NULL,
                  low REAL NOT NULL,
                  depth_pct REAL NOT NULL,
                  sessions INTEGER NOT NULL,
                  seq INTEGER NOT NULL,
                  PRIMARY KEY (instrument_id, pivot_date)
                ) WITHOUT ROWID""", """
                CREATE VIEW v_canslim_base AS
                SELECT i.symbol AS symbol, b.pivot_date, b.end_date, b.kind, b.pivot, b.low, b.depth_pct, b.sessions, b.seq
                FROM canslim_base b
                JOIN instrument i ON i.id = b.instrument_id""");
    }

    /**
     * v29: which charts draw a symbol's notes. A note given its symbol by hand is drawn by the "Saved notes" layer of
     * every dashboard that has one; a row here keeps that symbol's notes to the dashboards it lists (their uids,
     * comma-separated), set with {@code chartnotes draw}. A symbol with no row is drawn everywhere, as before.
     */
    private List<String> v29() {
        return List.of("""
                CREATE TABLE chart_note_limit (
                  symbol TEXT PRIMARY KEY,
                  dashboards TEXT NOT NULL,
                  set_at INTEGER NOT NULL
                ) WITHOUT ROWID""");
    }

    /**
     * v30: what Market Watch draws from, kept by {@code CanSlimMain marketwatch}.
     * <ul>
     *   <li>{@code index_member}: the members of the indices it follows, read from NSE's lists or, for an index NSE
     *       does not publish such as the SENSEX, from the settings. An index's members are replaced whenever its list
     *       is read; {@code index_position} is the order the page shows the indices in.</li>
     *   <li>{@code market_breadth}: for every session, how many stocks of the whole market closed above and below their
     *       10-, 20-, 50- and 200-day averages, out of those with that many sessions of bars ({@code counted}) and of
     *       all with a bar that day ({@code stocks}). Worked out again from {@code daily_bar} on each run.</li>
     *   <li>{@code daily_bar_reach}: how far back a stock's daily bars have been asked for, so a stock listed more
     *       recently than that is not asked again every night for bars that do not exist.</li>
     *   <li>{@code index_bar}: each index's own daily bars, from the broker, with its 14-day RSI (Wilder's).</li>
     * </ul>
     */
    private List<String> v30() {
        return List.of("""
                CREATE TABLE index_member (
                  index_name TEXT NOT NULL,
                  symbol TEXT NOT NULL,
                  exchange TEXT NOT NULL,
                  index_position INTEGER NOT NULL,
                  source TEXT NOT NULL,
                  fetched_at INTEGER NOT NULL,
                  PRIMARY KEY (index_name, symbol)
                ) WITHOUT ROWID""", """
                CREATE TABLE market_breadth (
                  session_date TEXT NOT NULL,
                  sma_days INTEGER NOT NULL,
                  above INTEGER NOT NULL,
                  below INTEGER NOT NULL,
                  counted INTEGER NOT NULL,
                  stocks INTEGER NOT NULL,
                  ts_epoch INTEGER NOT NULL,
                  computed_at INTEGER NOT NULL,
                  PRIMARY KEY (session_date, sma_days)
                ) WITHOUT ROWID""", """
                CREATE TABLE daily_bar_reach (
                  instrument_id INTEGER PRIMARY KEY REFERENCES instrument(id),
                  asked_from TEXT NOT NULL,
                  asked_at INTEGER NOT NULL
                )""", """
                CREATE TABLE index_bar (
                  index_name TEXT NOT NULL,
                  session_date TEXT NOT NULL,
                  ts_epoch INTEGER NOT NULL,
                  open REAL, high REAL, low REAL, close REAL NOT NULL,
                  rsi14 REAL,
                  fetched_at INTEGER NOT NULL,
                  PRIMARY KEY (index_name, session_date)
                ) WITHOUT ROWID""");
    }

    /**
     * v28: screener.in's AI summaries of earnings calls, read on request ({@code CanSlimMain summary}) for the Company
     * Details page: a line a row, in order, with its depth (0 a heading, 1 a point, 2 and more a point under a point).
     * A summary read again replaces the one held for that call.
     */
    private List<String> v28() {
        return List.of("""
                CREATE TABLE company_concall_summary (
                  instrument_id INTEGER NOT NULL REFERENCES instrument(id),
                  period TEXT NOT NULL,
                  line_no INTEGER NOT NULL,
                  depth INTEGER NOT NULL,
                  text TEXT NOT NULL,
                  source_url TEXT,
                  fetched_at INTEGER NOT NULL,
                  PRIMARY KEY (instrument_id, period, line_no)
                ) WITHOUT ROWID""");
    }

    /**
     * v27: daily market series from outside the broker, for the page linked from CAN SLIM: the US Treasury's 10- and
     * 2-year yields and the price of crude, read by {@code CanSlimMain markets}. One row a series a day, under names of
     * our own (US10Y, US2Y, BRENT, WTI); a reading read again replaces the one held.
     */
    private List<String> v27() {
        return List.of("""
                CREATE TABLE market_series (
                  series TEXT NOT NULL,
                  observed_on TEXT NOT NULL,
                  value REAL NOT NULL,
                  fetched_at INTEGER NOT NULL,
                  PRIMARY KEY (series, observed_on)
                ) WITHOUT ROWID""");
    }

    /**
     * v26: what a company has filed lately and its earnings calls, from the same screener.in page as its profile,
     * for the Company Details page. Both are replaced whenever the page is read, as the profile is: the filings are
     * the ones the page lists then (the latest five), with screener.in's one line on each, and the calls are the
     * latest eight with whatever links the page gives for them.
     */
    private List<String> v26() {
        List<String> ddl = new ArrayList<>();
        ddl.add("""
                CREATE TABLE company_announcement (
                  instrument_id INTEGER NOT NULL REFERENCES instrument(id),
                  position INTEGER NOT NULL,
                  announced_at INTEGER,
                  title TEXT NOT NULL,
                  summary TEXT,
                  url TEXT,
                  PRIMARY KEY (instrument_id, position)
                ) WITHOUT ROWID""");
        ddl.add("""
                CREATE TABLE company_concall (
                  instrument_id INTEGER NOT NULL REFERENCES instrument(id),
                  position INTEGER NOT NULL,
                  period TEXT NOT NULL,
                  transcript_url TEXT,
                  presentation_url TEXT,
                  recording_url TEXT,
                  summary_url TEXT,
                  PRIMARY KEY (instrument_id, position)
                ) WITHOUT ROWID""");
        return ddl;
    }

    /**
     * v25: more than one broker account. Each Groww login is a profile, and everything that belongs to an account -
     * its fills and what is derived from them, its balance and its holdings - is kept per profile. Stock data stays
     * shared: candles, sessions and windows are the same whoever looks at them.
     *
     * <p>Rows that were there before carry the empty profile, which means "not assigned yet": the application gives
     * them to the first configured profile when it starts ({@code AccountProfileRepository.adoptUnassigned}), so the
     * existing journal becomes the first account's without the migration having to know its name.
     *
     * <p>The trade id stays the key everything else hangs off (lots, reasons, notes and attributions follow their
     * trade), and the broker's trade id stays unique across profiles: the same fill can never land in two accounts.
     * The four tables keyed by date or position are rebuilt with the profile in the key. The views over them are
     * dropped first and redefined per profile at the end, because SQLite will not rename a table while a view names
     * one that is missing.
     */
    private List<String> v25() {
        List<String> ddl = new ArrayList<>();
        for (String view : List.of("v_account_equity", "v_equity_curve", "v_daily_pnl", "v_account_value",
                "v_current_holdings", "v_reason_frequency", "v_trade_markers", "v_bet")) {
            ddl.add("DROP VIEW IF EXISTS " + view);
        }

        ddl.add("ALTER TABLE trade ADD COLUMN profile TEXT NOT NULL DEFAULT ''");
        ddl.add("CREATE INDEX ix_trade_profile ON trade (profile, session_date)");
        ddl.add("ALTER TABLE realized_lot ADD COLUMN profile TEXT NOT NULL DEFAULT ''");

        ddl.add("""
                CREATE TABLE open_position_v25 (
                  profile TEXT NOT NULL DEFAULT '',
                  instrument_id INTEGER NOT NULL REFERENCES instrument(id),
                  product TEXT NOT NULL,
                  quantity INTEGER NOT NULL,
                  avg_cost REAL NOT NULL,
                  opened_ts INTEGER NOT NULL,
                  last_updated INTEGER NOT NULL,
                  PRIMARY KEY (profile, instrument_id, product)
                )""");
        ddl.add("""
                INSERT INTO open_position_v25 (profile, instrument_id, product, quantity, avg_cost, opened_ts, last_updated)
                SELECT '', instrument_id, product, quantity, avg_cost, opened_ts, last_updated FROM open_position""");
        ddl.add("DROP TABLE open_position");
        ddl.add("ALTER TABLE open_position_v25 RENAME TO open_position");

        ddl.add("""
                CREATE TABLE pnl_period_v25 (
                  id INTEGER PRIMARY KEY,
                  profile TEXT NOT NULL DEFAULT '',
                  period_type TEXT NOT NULL,
                  period_start TEXT NOT NULL,
                  period_end TEXT NOT NULL,
                  instrument_id INTEGER,
                  product TEXT,
                  trades INTEGER NOT NULL,
                  closed_lots INTEGER NOT NULL,
                  wins INTEGER NOT NULL,
                  losses INTEGER NOT NULL,
                  win_rate REAL,
                  gross_pnl REAL NOT NULL,
                  charges REAL NOT NULL,
                  net_pnl REAL NOT NULL,
                  turnover REAL NOT NULL,
                  charges_pct_turnover REAL,
                  avg_win REAL, avg_loss REAL, profit_factor REAL,
                  best_lot_pnl REAL, worst_lot_pnl REAL,
                  unrealized_end REAL,
                  computed_at INTEGER NOT NULL,
                  UNIQUE (profile, period_type, period_start, instrument_id, product)
                )""");
        ddl.add("""
                INSERT INTO pnl_period_v25 (id, profile, period_type, period_start, period_end, instrument_id, product,
                  trades, closed_lots, wins, losses, win_rate, gross_pnl, charges, net_pnl, turnover,
                  charges_pct_turnover, avg_win, avg_loss, profit_factor, best_lot_pnl, worst_lot_pnl, unrealized_end,
                  computed_at)
                SELECT id, '', period_type, period_start, period_end, instrument_id, product,
                  trades, closed_lots, wins, losses, win_rate, gross_pnl, charges, net_pnl, turnover,
                  charges_pct_turnover, avg_win, avg_loss, profit_factor, best_lot_pnl, worst_lot_pnl, unrealized_end,
                  computed_at
                FROM pnl_period""");
        ddl.add("DROP TABLE pnl_period");
        ddl.add("ALTER TABLE pnl_period_v25 RENAME TO pnl_period");

        ddl.add("""
                CREATE TABLE account_balance_v25 (
                  profile TEXT NOT NULL DEFAULT '',
                  session_date TEXT NOT NULL,
                  cash REAL NOT NULL,
                  invested REAL,
                  total REAL,
                  source TEXT NOT NULL,            -- 'manual' | 'broker'
                  recorded_at INTEGER NOT NULL,
                  margin_used REAL,
                  available REAL,
                  collateral REAL,
                  unpriced_holdings INTEGER,
                  fetched_at INTEGER,
                  PRIMARY KEY (profile, session_date)
                )""");
        ddl.add("""
                INSERT INTO account_balance_v25 (profile, session_date, cash, invested, total, source, recorded_at,
                  margin_used, available, collateral, unpriced_holdings, fetched_at)
                SELECT '', session_date, cash, invested, total, source, recorded_at,
                  margin_used, available, collateral, unpriced_holdings, fetched_at
                FROM account_balance""");
        ddl.add("DROP TABLE account_balance");
        ddl.add("ALTER TABLE account_balance_v25 RENAME TO account_balance");

        ddl.add("""
                CREATE TABLE account_holding_v25 (
                  profile       TEXT NOT NULL DEFAULT '',
                  session_date  TEXT NOT NULL,
                  symbol        TEXT NOT NULL,
                  isin          TEXT,
                  quantity      REAL NOT NULL,
                  average_price REAL NOT NULL,
                  last_price    REAL,
                  market_value  REAL NOT NULL,
                  unrealised    REAL,
                  recorded_at   INTEGER NOT NULL,
                  PRIMARY KEY (profile, session_date, symbol)
                ) WITHOUT ROWID""");
        ddl.add("""
                INSERT INTO account_holding_v25 (profile, session_date, symbol, isin, quantity, average_price,
                  last_price, market_value, unrealised, recorded_at)
                SELECT '', session_date, symbol, isin, quantity, average_price,
                  last_price, market_value, unrealised, recorded_at
                FROM account_holding""");
        ddl.add("DROP TABLE account_holding");
        ddl.add("ALTER TABLE account_holding_v25 RENAME TO account_holding");

        // The profiles the application was last started with, in the order they are configured: the dashboards' Account
        // picker lists them from here, the first one first, so it is the one a page opens on.
        ddl.add("""
                CREATE TABLE account_profile (
                  name TEXT PRIMARY KEY,
                  position INTEGER NOT NULL,
                  updated_at INTEGER NOT NULL
                )""");

        ddl.add("""
                CREATE VIEW v_bet AS
                SELECT t.id                        AS trade_id,
                       t.profile                   AS profile,
                       t.session_date              AS session_date,
                       t.executed_ts               AS executed_ts,
                       i.symbol                    AS symbol,
                       t.side                      AS side,
                       t.product                   AS product,
                       t.quantity                  AS quantity,
                       t.price                     AS price,
                       t.quantity * t.price        AS bet_amount,
                       COALESCE(t.charges_total, 0) AS charges,
                       COALESCE(json_extract(t.charges_json, '$.brokerage'), 0) AS brokerage,
                       COALESCE(json_extract(t.charges_json, '$.stt'), 0)
                         + COALESCE(json_extract(t.charges_json, '$.stamp'), 0)
                         + COALESCE(json_extract(t.charges_json, '$.gst'), 0)      AS taxes,
                       COALESCE(json_extract(t.charges_json, '$.exchange'), 0)
                         + COALESCE(json_extract(t.charges_json, '$.sebi'), 0)     AS fees
                FROM trade t JOIN instrument i ON i.id = t.instrument_id""");

        // One row per profile per day it traded; a dashboard adds up the profiles it is showing.
        ddl.add("""
                CREATE VIEW v_daily_pnl AS
                SELECT d.profile                            AS profile,
                       d.session_date                       AS session_date,
                       COALESCE(b.trades, 0)                AS trades,
                       COALESCE(b.bet_amount, 0)            AS bet_amount,
                       COALESCE(b.charges, 0)               AS charges,
                       COALESCE(b.taxes, 0)                 AS taxes,
                       COALESCE(b.brokerage, 0)             AS brokerage,
                       COALESCE(b.fees, 0)                  AS fees,
                       COALESCE(l.gross_pnl, 0)             AS gross_pnl,
                       COALESCE(l.net_pnl, 0)               AS net_pnl,
                       COALESCE(l.closed_lots, 0)           AS closed_lots,
                       COALESCE(l.wins, 0)                  AS wins
                FROM (SELECT DISTINCT profile, session_date FROM trade) d
                LEFT JOIN (SELECT profile, session_date,
                                  COUNT(*)          AS trades,
                                  SUM(bet_amount)   AS bet_amount,
                                  SUM(charges)      AS charges,
                                  SUM(taxes)        AS taxes,
                                  SUM(brokerage)    AS brokerage,
                                  SUM(fees)         AS fees
                           FROM v_bet GROUP BY profile, session_date) b
                       ON b.profile = d.profile AND b.session_date = d.session_date
                LEFT JOIN (SELECT s.profile                 AS profile,
                                  s.session_date            AS session_date,
                                  SUM(r.gross_pnl)          AS gross_pnl,
                                  SUM(r.net_pnl)            AS net_pnl,
                                  COUNT(*)                  AS closed_lots,
                                  SUM(CASE WHEN r.net_pnl > 0 THEN 1 ELSE 0 END) AS wins
                           FROM realized_lot r JOIN trade s ON s.id = r.sell_trade_id
                           GROUP BY s.profile, s.session_date) l
                       ON l.profile = d.profile AND l.session_date = d.session_date""");

        ddl.add("""
                CREATE VIEW v_equity_curve AS
                SELECT p.profile AS profile,
                       p.session_date AS session_date,
                       (SELECT SUM(net_pnl) FROM v_daily_pnl x
                         WHERE x.profile = p.profile AND x.session_date <= p.session_date) AS realized_net_cumulative,
                       (SELECT cash FROM account_balance a
                         WHERE a.profile = p.profile AND a.session_date <= p.session_date
                         ORDER BY a.session_date DESC LIMIT 1) AS recorded_cash,
                       (SELECT a.session_date FROM account_balance a
                         WHERE a.profile = p.profile AND a.session_date <= p.session_date
                         ORDER BY a.session_date DESC LIMIT 1) AS cash_as_of
                FROM v_daily_pnl p""");

        ddl.add("""
                CREATE VIEW v_trade_markers AS
                SELECT t.executed_ts AS ts_epoch,
                       t.profile      AS profile,
                       t.session_date AS session_date,
                       i.symbol       AS symbol,
                       t.side         AS side,
                       t.product      AS product,
                       t.quantity     AS quantity,
                       t.price        AS price,
                       t.quantity * t.price AS bet_amount
                FROM trade t JOIN instrument i ON i.id = t.instrument_id""");

        // net_pnl adds up the lots of every trade in the group. Until v25 the lookup sat outside the SUM, so it read
        // the lots of whichever one trade of the group SQLite happened to pick.
        ddl.add("""
                CREATE VIEW v_reason_frequency AS
                SELECT t.profile       AS profile,
                       r.reason_code   AS reason_code,
                       r.reason_source AS reason_source,
                       t.side          AS side,
                       t.session_date  AS session_date,
                       COUNT(*)        AS occurrences,
                       SUM(t.quantity * t.price) AS bet_amount,
                       SUM((SELECT COALESCE(SUM(l.net_pnl), 0) FROM realized_lot l
                             WHERE l.buy_trade_id = t.id OR l.sell_trade_id = t.id)) AS net_pnl
                FROM trade_reason r JOIN trade t ON t.id = r.trade_id
                GROUP BY t.profile, r.reason_code, r.reason_source, t.side, t.session_date""");

        ddl.add("""
                CREATE VIEW v_account_value AS
                SELECT profile,
                       session_date,
                       cash                                   AS cash,
                       COALESCE(margin_used, 0)               AS margin_used,
                       COALESCE(available, cash)              AS available,
                       COALESCE(collateral, 0)                AS collateral,
                       COALESCE(invested, 0)                  AS holdings_value,
                       COALESCE(total, cash + COALESCE(invested, 0)) AS total,
                       COALESCE(unpriced_holdings, 0)         AS unpriced_holdings,
                       source,
                       fetched_at,
                       recorded_at
                FROM account_balance""");

        // Every profile gets a row on every day any of them traded or was read, so a dashboard adding profiles up never
        // drops one on a day only the other was active: that day it carries its last reading, or its P&L so far.
        ddl.add("""
                CREATE VIEW v_account_equity AS
                WITH profiles AS (
                  SELECT profile FROM trade
                  UNION
                  SELECT profile FROM account_balance
                ),
                dates AS (
                  SELECT session_date FROM trade
                  UNION
                  SELECT session_date FROM account_balance
                ),
                days AS (SELECT p.profile, d.session_date FROM profiles p CROSS JOIN dates d)
                SELECT d.profile AS profile,
                       d.session_date AS session_date,
                       (SELECT SUM(p.net_pnl) FROM v_daily_pnl p
                         WHERE p.profile = d.profile AND p.session_date <= d.session_date) AS realized_net_cumulative,
                       a.cash                                      AS broker_cash,
                       a.holdings_value                            AS broker_holdings,
                       a.total                                     AS broker_total,
                       COALESCE(a.total,
                                (SELECT b.total FROM v_account_value b
                                  WHERE b.profile = d.profile AND b.session_date <= d.session_date
                                  ORDER BY b.session_date DESC LIMIT 1),
                                (SELECT SUM(p.net_pnl) FROM v_daily_pnl p
                                  WHERE p.profile = d.profile AND p.session_date <= d.session_date)) AS account_value,
                       CASE WHEN a.total IS NOT NULL THEN a.source
                            WHEN EXISTS (SELECT 1 FROM v_account_value b
                                          WHERE b.profile = d.profile AND b.session_date <= d.session_date) THEN 'carried'
                            ELSE 'derived' END                      AS basis
                FROM days d
                LEFT JOIN v_account_value a ON a.profile = d.profile AND a.session_date = d.session_date""");

        // Each profile's holdings as of the last day they were read for it.
        ddl.add("""
                CREATE VIEW v_current_holdings AS
                SELECT h.profile, h.session_date, h.symbol, h.quantity, h.average_price, h.last_price,
                       h.market_value, h.unrealised,
                       CASE WHEN h.last_price IS NULL OR h.average_price <= 0 THEN NULL
                            ELSE (h.last_price - h.average_price) * 100.0 / h.average_price
                       END AS unrealised_pct
                FROM account_holding h
                WHERE h.session_date = (SELECT MAX(x.session_date) FROM account_holding x WHERE x.profile = h.profile)""");
        return ddl;
    }

    /**
     * v16: intraday volume becomes the volume within each candle.
     *
     * <p>Until now candles were stored as the feed reports them - the session's
     * running total - which made VWAP, volume ratios and the volume bars wrong.
     * The ingest path now differences the feed; this does the same to what was
     * already stored. The running maximum (not the previous row) is differenced
     * so a zero-volume glitch cannot produce a negative or a lump. Session
     * totals are then rebuilt from the converted candles.
     */
    private List<String> v16() {
        List<String> ddl = new ArrayList<>();
        ddl.add("""
                CREATE TEMP TABLE candle_volume_fix AS
                SELECT instrument_id, interval_minutes, ts_epoch,
                       cum - LAG(cum, 1, 0) OVER (
                           PARTITION BY instrument_id, interval_minutes, day ORDER BY ts_epoch) AS own
                FROM (SELECT instrument_id, interval_minutes, ts_epoch,
                             date(ts_epoch, 'unixepoch', '+330 minutes') AS day,
                             MAX(volume) OVER (
                                 PARTITION BY instrument_id, interval_minutes,
                                              date(ts_epoch, 'unixepoch', '+330 minutes')
                                 ORDER BY ts_epoch) AS cum
                      FROM candle WHERE interval_minutes < 1440)""");
        ddl.add("CREATE INDEX temp.ix_candle_volume_fix ON candle_volume_fix (instrument_id, interval_minutes, ts_epoch)");
        ddl.add("""
                UPDATE candle SET volume = (
                  SELECT f.own FROM candle_volume_fix f
                  WHERE f.instrument_id = candle.instrument_id
                    AND f.interval_minutes = candle.interval_minutes
                    AND f.ts_epoch = candle.ts_epoch)
                WHERE interval_minutes < 1440""");
        ddl.add("DROP TABLE candle_volume_fix");
        ddl.add("""
                CREATE TEMP TABLE live_volume_fix AS
                SELECT instrument_id, interval_minutes, ts_epoch,
                       cum - LAG(cum, 1, 0) OVER (
                           PARTITION BY instrument_id, interval_minutes, session_date ORDER BY ts_epoch) AS own
                FROM (SELECT instrument_id, interval_minutes, ts_epoch, session_date,
                             MAX(volume) OVER (
                                 PARTITION BY instrument_id, interval_minutes, session_date
                                 ORDER BY ts_epoch) AS cum
                      FROM live_candle)""");
        ddl.add("CREATE INDEX temp.ix_live_volume_fix ON live_volume_fix (instrument_id, interval_minutes, ts_epoch)");
        ddl.add("""
                UPDATE live_candle SET volume = (
                  SELECT f.own FROM live_volume_fix f
                  WHERE f.instrument_id = live_candle.instrument_id
                    AND f.interval_minutes = live_candle.interval_minutes
                    AND f.ts_epoch = live_candle.ts_epoch)""");
        ddl.add("DROP TABLE live_volume_fix");
        ddl.add("""
                UPDATE trading_day SET volume = COALESCE((
                  SELECT SUM(c.volume) FROM candle c
                  WHERE c.instrument_id = trading_day.instrument_id
                    AND c.interval_minutes = trading_day.interval_minutes
                    AND date(c.ts_epoch, 'unixepoch', '+330 minutes') = trading_day.session_date),
                  volume)""");
        return ddl;
    }

    /**
     * v17: CAN SLIM. Daily-interval bars for whatever a scan priced - screened
     * candidates are mostly outside the intraday universe, so they cannot come
     * from {@code trading_day} - and each scan's market reading and per-stock
     * scores, kept per run so a signal's history can be read back.
     */
    private List<String> v17() {
        List<String> ddl = new ArrayList<>();
        ddl.add("""
                CREATE TABLE daily_bar (
                  instrument_id INTEGER NOT NULL REFERENCES instrument(id),
                  session_date TEXT NOT NULL,
                  ts_epoch INTEGER NOT NULL,
                  open REAL, high REAL, low REAL, close REAL, volume INTEGER,
                  PRIMARY KEY (instrument_id, session_date)
                ) WITHOUT ROWID""");
        ddl.add("""
                CREATE TABLE canslim_run (
                  id INTEGER PRIMARY KEY,
                  run_at INTEGER NOT NULL,
                  as_of TEXT,
                  query TEXT,
                  screened INTEGER NOT NULL,
                  evaluated INTEGER NOT NULL,
                  market_symbol TEXT,
                  market_state TEXT NOT NULL,
                  market_close REAL,
                  market_sma50 REAL,
                  market_sma200 REAL,
                  distribution_days INTEGER,
                  market_note TEXT
                )""");
        ddl.add("""
                CREATE TABLE canslim_score (
                  run_id INTEGER NOT NULL REFERENCES canslim_run(id) ON DELETE CASCADE,
                  instrument_id INTEGER NOT NULL REFERENCES instrument(id),
                  source TEXT NOT NULL,
                  as_of TEXT,
                  close REAL,
                  letters TEXT NOT NULL,
                  letters_passed INTEGER NOT NULL,
                  c_pass INTEGER, a_pass INTEGER, n_pass INTEGER, s_pass INTEGER,
                  l_pass INTEGER, i_pass INTEGER, m_pass INTEGER,
                  qtr_profit_growth REAL, qtr_sales_growth REAL, profit_growth_3y REAL, roe REAL,
                  institutional_change REAL,
                  rs_rating INTEGER, weighted_return REAL, up_down_volume REAL,
                  pct_from_high REAL, sma50 REAL, sma200 REAL, volume_ratio REAL, dry_up_ratio REAL,
                  pivot REAL, pivot_date TEXT, base_sessions INTEGER, base_depth_pct REAL, pct_from_pivot REAL,
                  breakout_date TEXT, buy_point REAL,
                  signal TEXT NOT NULL,
                  reason TEXT,
                  ratios_json TEXT,
                  PRIMARY KEY (run_id, instrument_id)
                )""");
        ddl.add("CREATE INDEX ix_canslim_score_signal ON canslim_score (signal)");
        ddl.add("""
                CREATE VIEW v_canslim_latest AS
                SELECT i.symbol AS symbol, s.*, r.run_at, r.market_state
                FROM canslim_score s
                JOIN canslim_run r ON r.id = s.run_id
                JOIN instrument i  ON i.id = s.instrument_id
                WHERE s.run_id = (SELECT MAX(id) FROM canslim_run)""");
        ddl.add("""
                CREATE VIEW v_canslim_signal_history AS
                SELECT i.symbol AS symbol, s.as_of, s.signal, s.letters, s.rs_rating, s.close,
                       s.pivot, s.reason, r.run_at, r.market_state
                FROM canslim_score s
                JOIN canslim_run r ON r.id = s.run_id
                JOIN instrument i  ON i.id = s.instrument_id""");
        ddl.add("""
                CREATE VIEW v_daily_bars AS
                SELECT i.symbol AS symbol, b.session_date, b.ts_epoch,
                       b.open, b.high, b.low, b.close, b.volume,
                       CASE WHEN COUNT(b.close) OVER w50 < 50 THEN NULL
                            ELSE AVG(b.close) OVER w50 END AS sma50,
                       CASE WHEN COUNT(b.close) OVER w200 < 200 THEN NULL
                            ELSE AVG(b.close) OVER w200 END AS sma200
                FROM daily_bar b JOIN instrument i ON i.id = b.instrument_id
                WINDOW w50  AS (PARTITION BY b.instrument_id ORDER BY b.session_date
                                ROWS BETWEEN 49 PRECEDING AND CURRENT ROW),
                       w200 AS (PARTITION BY b.instrument_id ORDER BY b.session_date
                                ROWS BETWEEN 199 PRECEDING AND CURRENT ROW)""");
        return ddl;
    }

    /**
     * v18: fundamentals read from screener.in company pages. They change once a
     * quarter, so a fetch is kept for days rather than repeated every night. An
     * empty ratio set is kept too: it records that the page had nothing (an ETF),
     * so that is not asked again either.
     */
    private List<String> v18() {
        return List.of("""
                CREATE TABLE screener_fundamentals (
                  instrument_id INTEGER PRIMARY KEY REFERENCES instrument(id),
                  fetched_at INTEGER NOT NULL,
                  ratios_json TEXT NOT NULL
                )""");
    }

    /**
     * v19: which quarter each cached page showed. A page's figures change when the company
     * reports, so the copy is judged by the quarter it carries and the calendar, not by its age.
     * Rows from before this carry none, which reads as "unknown: fetch once more".
     */
    private List<String> v19() {
        return List.of(
                "ALTER TABLE screener_fundamentals ADD COLUMN results_quarter TEXT",
                "ALTER TABLE screener_fundamentals ADD COLUMN holding_quarter TEXT");
    }

    /**
     * v20: listings the candle API refuses or has no bars for. The instrument list names thousands of
     * symbols and says nothing about which ones the API will serve, so a market scan learns it by being
     * refused; this keeps what it learned. Keyed by symbol and exchange, not by instrument, because a
     * refused listing has no reason to become one.
     */
    private List<String> v20() {
        return List.of("""
                CREATE TABLE market_reject (
                  symbol TEXT NOT NULL,
                  exchange TEXT NOT NULL,
                  reason TEXT NOT NULL,
                  first_rejected_at INTEGER NOT NULL,
                  last_rejected_at INTEGER NOT NULL,
                  times INTEGER NOT NULL,
                  PRIMARY KEY (symbol, exchange)
                ) WITHOUT ROWID""");
    }

    /**
     * v21: what you thought when you took a trade. One row per fill, so a note survives every
     * re-import and rebuild (fills are insert-if-absent, and nothing here is derived), and the
     * dashboards can join it to a fill directly. A call is usually many fills of one order, so the
     * same note is written against each of them.
     */
    private List<String> v21() {
        return List.of("""
                CREATE TABLE trade_note (
                  trade_id INTEGER PRIMARY KEY REFERENCES trade(id) ON DELETE CASCADE,
                  sentiment TEXT,
                  note TEXT,
                  noted_at INTEGER NOT NULL
                )""");
    }

    /**
     * v22: the notes written on the charts. Grafana keeps them in its own database, so they were not
     * in the journal, and a note exists only as long as Grafana's volume does. This is the analyzer's
     * copy, keyed by Grafana's annotation id so a sync can be repeated: edits update the row, and a note
     * deleted in Grafana is marked (deleted_at) rather than lost. The symbol comes from a tag that names
     * an instrument; a note with none can be given one by hand (symbol_source MANUAL), which a later sync
     * leaves alone. The sentiment is the first tag that is a generic sentiment once aliases are applied.
     */
    private List<String> v22() {
        return List.of("""
                CREATE TABLE chart_note (
                  grafana_id INTEGER PRIMARY KEY,
                  dashboard_uid TEXT,
                  panel_id INTEGER,
                  symbol TEXT,
                  symbol_source TEXT,
                  noted_at INTEGER NOT NULL,
                  noted_to INTEGER,
                  sentiment TEXT,
                  tags TEXT NOT NULL,
                  note TEXT,
                  synced_at INTEGER NOT NULL,
                  deleted_at INTEGER
                )""",
                "CREATE INDEX ix_chart_note_symbol ON chart_note (symbol, noted_at)");
    }

    /**
     * v23: the Watchlist ranks complete sessions only, and keeps a record of how its shortlists did.
     *
     * <p>A session is complete when its last candle is from the final minutes of the day (15:25 IST or
     * later, which is 09:55 UTC: {@code last_candle_ts % 86400 >= 35700}). A session ingested while the
     * market is open ends early, so its close is just the price at that moment; ranking on it let a
     * half-day row decide the shortlist. Those rows are skipped, so the ranking is always "as of the
     * last full session", which is what a pre-open shortlist is.
     *
     * <p>{@code v_bullish_history} is the score for every complete session, so a past evening's
     * shortlist can be rebuilt; {@code v_bullish_ranking} is its latest row per symbol, as before.
     * {@code watchlist_pick} stores each evening's shortlist. Nothing about what happened next is
     * stored: {@code v_watchlist_outcome} reads it from the stored sessions, so a session that is
     * later re-ingested corrects its own scorecard.
     *
     * <p>{@code v_session_move} is one complete session as moves from the open, and from the previous
     * complete session's close. {@code v_open_excursion} averages the last twenty of them per symbol:
     * how far above and below its open a stock typically goes, and how often it gets 1% either way,
     * which is what a 0.6% or 1% sell target and a stop have to be set against.
     */
    private List<String> v23() {
        List<String> ddl = new ArrayList<>();
        ddl.add("DROP VIEW v_bullish_ranking");

        ddl.add("""
                CREATE VIEW v_session_move AS
                SELECT symbol, session_date, ts_epoch, open, high, low, close,
                       CASE WHEN prev_close > 0 THEN (open - prev_close) / prev_close * 100.0 END
                         AS gap_pct,
                       (close - open) / open * 100.0                                           AS open_to_close_pct,
                       CASE WHEN prev_close > 0 THEN (close - prev_close) / prev_close * 100.0 END
                         AS close_to_close_pct,
                       (high - open) / open * 100.0                                            AS high_vs_open_pct,
                       (low - open) / open * 100.0                                             AS low_vs_open_pct
                FROM (
                  SELECT i.symbol AS symbol, t.session_date AS session_date,
                         t.first_candle_ts AS ts_epoch, t.open, t.high, t.low, t.close,
                         LAG(t.close) OVER (PARTITION BY t.instrument_id ORDER BY t.session_date) AS prev_close
                  FROM trading_day t JOIN instrument i ON i.id = t.instrument_id
                  WHERE t.open > 0 AND t.last_candle_ts % 86400 >= 35700
                )""");

        ddl.add("""
                CREATE VIEW v_open_excursion AS
                SELECT symbol,
                       COUNT(*)                                                    AS sessions,
                       AVG(high_vs_open_pct)                                       AS avg_high_vs_open_pct,
                       AVG(low_vs_open_pct)                                        AS avg_low_vs_open_pct,
                       100.0 * SUM(CASE WHEN high_vs_open_pct >= 1.0 THEN 1 ELSE 0 END) / COUNT(*)
                         AS pct_sessions_up_1,
                       100.0 * SUM(CASE WHEN low_vs_open_pct <= -1.0 THEN 1 ELSE 0 END) / COUNT(*)
                         AS pct_sessions_down_1
                FROM (
                  SELECT m.*, ROW_NUMBER() OVER (PARTITION BY m.symbol ORDER BY m.session_date DESC) AS recency
                  FROM v_session_move m
                )
                WHERE recency <= 20
                GROUP BY symbol""");

        ddl.add("""
                CREATE VIEW v_bullish_history AS
                SELECT symbol, session_date, ts_epoch, open, high, low, close, volume,
                       sma20, sma50, rsi14, trend_score, ret5, pct_above_sma20,
                       ROUND(pct_above_sma20 + ret5
                             + CASE WHEN rsi14 IS NULL THEN 0 ELSE (rsi14 - 50) / 10.0 END
                             - CASE WHEN rsi14 > 75 THEN (rsi14 - 75) / 5.0 ELSE 0 END, 3)
                       AS bullish_score
                FROM (
                  SELECT t.*,
                         CASE WHEN t.sma20 IS NULL OR t.sma20 = 0 THEN NULL
                              ELSE (t.close - t.sma20) / t.sma20 * 100.0 END AS pct_above_sma20,
                         CASE WHEN LAG(t.close, 5) OVER p IS NULL THEN NULL
                              ELSE (t.close - LAG(t.close, 5) OVER p)
                                   / LAG(t.close, 5) OVER p * 100.0 END      AS ret5,
                         d.last_candle_ts                                    AS last_candle_ts
                  FROM v_symbol_trend t
                  JOIN instrument i ON i.symbol = t.symbol
                  JOIN trading_day d ON d.instrument_id = i.id AND d.session_date = t.session_date
                  WINDOW p AS (PARTITION BY t.symbol ORDER BY t.session_date)
                )
                WHERE last_candle_ts % 86400 >= 35700""");

        ddl.add("""
                CREATE VIEW v_bullish_ranking AS
                SELECT symbol, session_date, ts_epoch, open, high, low, close, volume,
                       sma20, sma50, rsi14, trend_score, ret5, pct_above_sma20, bullish_score
                FROM (
                  SELECT h.*, ROW_NUMBER() OVER (PARTITION BY h.symbol ORDER BY h.session_date DESC) AS recency
                  FROM v_bullish_history h
                )
                WHERE recency = 1""");

        ddl.add("""
                CREATE TABLE watchlist_pick (
                  as_of_date TEXT NOT NULL,
                  rank INTEGER NOT NULL,
                  instrument_id INTEGER NOT NULL REFERENCES instrument(id),
                  score REAL NOT NULL,
                  close REAL,
                  pct_above_sma20 REAL,
                  ret5 REAL,
                  rsi14 REAL,
                  source TEXT NOT NULL,
                  picked_at INTEGER NOT NULL,
                  PRIMARY KEY (as_of_date, rank)
                )""");

        ddl.add("""
                CREATE VIEW v_watchlist_outcome AS
                SELECT p.as_of_date, p.rank, i.symbol, p.score, p.source, m.session_date AS next_date,
                       m.gap_pct, m.open_to_close_pct, m.close_to_close_pct,
                       m.high_vs_open_pct, m.low_vs_open_pct,
                       a.names                  AS market_names,
                       a.avg_gap_pct            AS market_gap_pct,
                       a.avg_open_to_close_pct  AS market_open_to_close_pct,
                       a.avg_close_to_close_pct AS market_close_to_close_pct
                FROM watchlist_pick p
                JOIN instrument i ON i.id = p.instrument_id
                JOIN v_session_move m
                  ON m.symbol = i.symbol
                 AND m.session_date = (SELECT MIN(n.session_date) FROM v_session_move n
                                       WHERE n.symbol = i.symbol AND n.session_date > p.as_of_date)
                JOIN (SELECT session_date, COUNT(*) AS names,
                             AVG(gap_pct) AS avg_gap_pct,
                             AVG(open_to_close_pct) AS avg_open_to_close_pct,
                             AVG(close_to_close_pct) AS avg_close_to_close_pct
                      FROM v_session_move GROUP BY session_date) a
                  ON a.session_date = m.session_date""");
        return ddl;
    }

    /**
     * v24: what a company does and how it is doing, from its screener.in page, for the Candles and Calls
     * page: headline ratios and growth, the latest quarters' revenue and profit, and who holds the shares.
     *
     * <p>A row with only {@code fetched_at} says "asked, and the page had nothing" (an ETF), so it is not
     * asked again every night. The price-dependent ratios are stored as the page showed them together with
     * that price, and {@code v_company_fundamentals} restates them at the latest price we hold, from the
     * figures that do not move with it: earnings per share, book value and the share count (market cap over
     * price). Money is in crore rupees except per-share figures; shareholding is in percent of shares.
     */
    private List<String> v24() {
        List<String> ddl = new ArrayList<>();
        ddl.add("""
                CREATE TABLE company_profile (
                  instrument_id INTEGER PRIMARY KEY REFERENCES instrument(id),
                  fetched_at INTEGER NOT NULL,
                  results_quarter TEXT,
                  holding_quarter TEXT,
                  about TEXT,
                  classification TEXT,
                  market_cap_cr REAL,
                  price REAL,
                  high_52w REAL,
                  low_52w REAL,
                  pe REAL,
                  book_value REAL,
                  dividend_yield REAL,
                  roce REAL,
                  roe REAL,
                  face_value REAL,
                  eps_ttm REAL,
                  debt_to_equity REAL,
                  sales_growth_ttm REAL,
                  sales_growth_3y REAL,
                  profit_growth_ttm REAL,
                  profit_growth_3y REAL
                )""");
        ddl.add("""
                CREATE TABLE company_quarter (
                  instrument_id INTEGER NOT NULL REFERENCES instrument(id),
                  period TEXT NOT NULL,
                  sales REAL,
                  net_profit REAL,
                  eps REAL,
                  PRIMARY KEY (instrument_id, period)
                ) WITHOUT ROWID""");
        ddl.add("""
                CREATE TABLE company_holding (
                  instrument_id INTEGER NOT NULL REFERENCES instrument(id),
                  period TEXT NOT NULL,
                  promoters REAL,
                  fiis REAL,
                  diis REAL,
                  government REAL,
                  public REAL,
                  others REAL,
                  shareholders REAL,
                  PRIMARY KEY (instrument_id, period)
                ) WITHOUT ROWID""");
        ddl.add("""
                CREATE VIEW v_company_fundamentals AS
                SELECT symbol, instrument_id, fetched_at, results_quarter, holding_quarter, about, classification,
                       price AS price_when_read, price_now,
                       CASE WHEN price > 0 THEN market_cap_cr * price_now / price END      AS market_cap_now_cr,
                       CASE WHEN eps_ttm > 0 THEN price_now / eps_ttm END                  AS pe_now,
                       CASE WHEN book_value > 0 THEN price_now / book_value END            AS pb_now,
                       CASE WHEN price > 0 AND price_now > 0
                            THEN dividend_yield * price / price_now END                    AS dividend_yield_now,
                       book_value, eps_ttm, debt_to_equity, roe, roce, face_value,
                       COALESCE(week52_high, high_52w) AS high_52w, COALESCE(week52_low, low_52w) AS low_52w,
                       CASE WHEN COALESCE(week52_high, high_52w) > 0
                            THEN (price_now / COALESCE(week52_high, high_52w) - 1) * 100 END AS pct_from_52w_high,
                       sales_growth_ttm, sales_growth_3y, profit_growth_ttm, profit_growth_3y
                FROM (
                  SELECT i.symbol AS symbol, p.*, w.week52_high AS week52_high, w.week52_low AS week52_low,
                         COALESCE((SELECT l.close FROM live_candle l
                                   WHERE l.instrument_id = p.instrument_id ORDER BY l.ts_epoch DESC LIMIT 1),
                                  (SELECT t.close FROM trading_day t
                                   WHERE t.instrument_id = p.instrument_id ORDER BY t.session_date DESC LIMIT 1),
                                  p.price) AS price_now
                  FROM company_profile p
                  JOIN instrument i ON i.id = p.instrument_id
                  LEFT JOIN symbol_week52 w ON w.instrument_id = p.instrument_id
                )""");
        return ddl;
    }

    /** v1: candle history, sessions and the gain opportunities derived from them. */
    private List<String> v1() {
        List<String> ddl = new ArrayList<>();
        ddl.add("""
                CREATE TABLE instrument (
                  id INTEGER PRIMARY KEY,
                  symbol TEXT NOT NULL,
                  exchange TEXT NOT NULL,
                  segment TEXT NOT NULL,
                  name TEXT,
                  UNIQUE (symbol, exchange, segment)
                )""");
        ddl.add("""
                CREATE TABLE trading_day (
                  id INTEGER PRIMARY KEY,
                  instrument_id INTEGER NOT NULL REFERENCES instrument(id),
                  session_date TEXT NOT NULL,
                  interval_minutes INTEGER NOT NULL,
                  open REAL, high REAL, low REAL, close REAL, volume INTEGER,
                  day_change_pct REAL,
                  candle_count INTEGER NOT NULL,
                  first_candle_ts INTEGER, last_candle_ts INTEGER,
                  source TEXT NOT NULL,
                  ingested_at INTEGER NOT NULL,
                  UNIQUE (instrument_id, session_date, interval_minutes)
                )""");
        ddl.add("CREATE INDEX ix_trading_day_date ON trading_day (session_date)");
        ddl.add("""
                CREATE TABLE gain_opportunity (
                  id INTEGER PRIMARY KEY,
                  trading_day_id INTEGER NOT NULL REFERENCES trading_day(id) ON DELETE CASCADE,
                  detector_version TEXT NOT NULL,
                  rank INTEGER NOT NULL,
                  entry_ts INTEGER NOT NULL,
                  exit_ts INTEGER NOT NULL,
                  entry_price REAL NOT NULL,
                  exit_price REAL NOT NULL,
                  gain_pct REAL NOT NULL,
                  duration_minutes INTEGER NOT NULL,
                  UNIQUE (trading_day_id, detector_version, rank)
                )""");
        ddl.add("CREATE INDEX ix_opp_gain ON gain_opportunity (gain_pct DESC)");
        ddl.add("""
                CREATE TABLE candle (
                  instrument_id INTEGER NOT NULL REFERENCES instrument(id),
                  interval_minutes INTEGER NOT NULL,
                  ts_epoch INTEGER NOT NULL,
                  open REAL, high REAL, low REAL, close REAL, volume INTEGER,
                  PRIMARY KEY (instrument_id, interval_minutes, ts_epoch)
                ) WITHOUT ROWID""");
        ddl.add("""
                CREATE TABLE non_trading_day (
                  session_date TEXT PRIMARY KEY,
                  reason TEXT,
                  observed_at INTEGER NOT NULL
                )""");
        ddl.add("""
                CREATE TABLE ingestion_run (
                  id INTEGER PRIMARY KEY,
                  started_at INTEGER NOT NULL,
                  finished_at INTEGER,
                  session_date TEXT,
                  mode TEXT,
                  requested INTEGER, succeeded INTEGER, failed INTEGER,
                  status TEXT
                )""");
        ddl.add("""
                CREATE TABLE ingestion_failure (
                  id INTEGER PRIMARY KEY,
                  run_id INTEGER NOT NULL REFERENCES ingestion_run(id),
                  symbol TEXT NOT NULL,
                  session_date TEXT NOT NULL,
                  error_type TEXT, message TEXT, attempts INTEGER
                )""");
        ddl.add("""
                CREATE TABLE hot_window (
                  id INTEGER PRIMARY KEY,
                  instrument_id INTEGER REFERENCES instrument(id),
                  bucket_start_minute INTEGER NOT NULL,
                  bucket_minutes INTEGER NOT NULL,
                  lookback_days INTEGER NOT NULL,
                  hits INTEGER NOT NULL,
                  sessions INTEGER NOT NULL,
                  hit_rate REAL NOT NULL,
                  hit_rate_lcb REAL NOT NULL,
                  mean_gain_pct REAL,
                  median_gain_pct REAL,
                  computed_at INTEGER NOT NULL,
                  UNIQUE (instrument_id, bucket_start_minute, bucket_minutes, lookback_days)
                )""");
        ddl.add("""
                CREATE TABLE event (
                  id INTEGER PRIMARY KEY,
                  instrument_id INTEGER NOT NULL REFERENCES instrument(id),
                  ts_epoch INTEGER NOT NULL,
                  session_date TEXT NOT NULL,
                  event_type TEXT NOT NULL,
                  strength REAL,
                  detector_version TEXT NOT NULL,
                  UNIQUE (instrument_id, ts_epoch, event_type, detector_version)
                )""");
        ddl.add("""
                CREATE TABLE model_version (
                  id INTEGER PRIMARY KEY,
                  name TEXT NOT NULL UNIQUE,
                  trained_at INTEGER,
                  train_from TEXT, train_to TEXT,
                  metrics_json TEXT,
                  active INTEGER NOT NULL DEFAULT 0
                )""");
        ddl.add("""
                CREATE TABLE prediction (
                  id INTEGER PRIMARY KEY,
                  model_version_id INTEGER NOT NULL REFERENCES model_version(id),
                  instrument_id INTEGER NOT NULL REFERENCES instrument(id),
                  ts_epoch INTEGER NOT NULL,
                  session_date TEXT NOT NULL,
                  signal TEXT NOT NULL,
                  probability REAL NOT NULL,
                  horizon_minutes INTEGER NOT NULL,
                  realized_return_pct REAL,
                  UNIQUE (model_version_id, instrument_id, ts_epoch)
                )""");
        ddl.add("""
                CREATE TABLE alert_schedule (
                  id INTEGER PRIMARY KEY,
                  session_date TEXT NOT NULL,
                  fire_at_epoch INTEGER NOT NULL,
                  instrument_id INTEGER REFERENCES instrument(id),
                  symbol TEXT,
                  rule TEXT NOT NULL,
                  payload TEXT,
                  status TEXT NOT NULL
                )""");
        ddl.add("""
                CREATE TABLE alert_log (
                  id INTEGER PRIMARY KEY,
                  session_date TEXT NOT NULL,
                  fired_at_epoch INTEGER NOT NULL,
                  symbol TEXT,
                  rule TEXT NOT NULL,
                  severity TEXT NOT NULL,
                  title TEXT NOT NULL,
                  message TEXT NOT NULL,
                  idempotency_key TEXT NOT NULL UNIQUE
                )""");
        return ddl;
    }


    /**
     * v4: why a trade was taken, what the account is worth, and the views the
     * dashboards read.
     *
     * <p>The views exist so reporting logic lives in one place rather than being
     * retyped into every Grafana panel; they are also the documentation of what
     * each dashboard number actually means.
     */
    private List<String> v4() {
        List<String> ddl = new ArrayList<>();
        ddl.add("""
                CREATE TABLE trade_reason (
                  id INTEGER PRIMARY KEY,
                  trade_id INTEGER NOT NULL REFERENCES trade(id) ON DELETE CASCADE,
                  reason_code TEXT NOT NULL,
                  reason_source TEXT NOT NULL,     -- MANUAL | EVENT | ALERT | MODEL | UNEXPLAINED
                  detail TEXT,
                  recorded_at INTEGER NOT NULL,
                  UNIQUE (trade_id, reason_code, reason_source)
                )""");
        ddl.add("CREATE INDEX ix_trade_reason_code ON trade_reason (reason_code)");
        ddl.add("""
                CREATE TABLE account_balance (
                  session_date TEXT PRIMARY KEY,
                  cash REAL NOT NULL,
                  invested REAL,
                  total REAL,
                  source TEXT NOT NULL,            -- 'manual' | 'broker'
                  recorded_at INTEGER NOT NULL
                )""");

        // Turnover is the money put at risk on a fill - the "bet amount".
        ddl.add("""
                CREATE VIEW v_bet AS
                SELECT t.id                        AS trade_id,
                       t.session_date              AS session_date,
                       t.executed_ts               AS executed_ts,
                       i.symbol                    AS symbol,
                       t.side                      AS side,
                       t.product                   AS product,
                       t.quantity                  AS quantity,
                       t.price                     AS price,
                       t.quantity * t.price        AS bet_amount,
                       COALESCE(t.charges_total, 0) AS charges,
                       COALESCE(json_extract(t.charges_json, '$.brokerage'), 0) AS brokerage,
                       COALESCE(json_extract(t.charges_json, '$.stt'), 0)
                         + COALESCE(json_extract(t.charges_json, '$.stamp'), 0)
                         + COALESCE(json_extract(t.charges_json, '$.gst'), 0)      AS taxes,
                       COALESCE(json_extract(t.charges_json, '$.exchange'), 0)
                         + COALESCE(json_extract(t.charges_json, '$.sebi'), 0)     AS fees
                FROM trade t JOIN instrument i ON i.id = t.instrument_id""");

        ddl.add("""
                CREATE VIEW v_daily_pnl AS
                SELECT d.session_date                       AS session_date,
                       COALESCE(b.trades, 0)                AS trades,
                       COALESCE(b.bet_amount, 0)            AS bet_amount,
                       COALESCE(b.charges, 0)               AS charges,
                       COALESCE(b.taxes, 0)                 AS taxes,
                       COALESCE(b.brokerage, 0)             AS brokerage,
                       COALESCE(b.fees, 0)                  AS fees,
                       COALESCE(l.gross_pnl, 0)             AS gross_pnl,
                       COALESCE(l.net_pnl, 0)               AS net_pnl,
                       COALESCE(l.closed_lots, 0)           AS closed_lots,
                       COALESCE(l.wins, 0)                  AS wins
                FROM (SELECT DISTINCT session_date FROM trade) d
                LEFT JOIN (SELECT session_date,
                                  COUNT(*)          AS trades,
                                  SUM(bet_amount)   AS bet_amount,
                                  SUM(charges)      AS charges,
                                  SUM(taxes)        AS taxes,
                                  SUM(brokerage)    AS brokerage,
                                  SUM(fees)         AS fees
                           FROM v_bet GROUP BY session_date) b ON b.session_date = d.session_date
                LEFT JOIN (SELECT s.session_date            AS session_date,
                                  SUM(r.gross_pnl)          AS gross_pnl,
                                  SUM(r.net_pnl)            AS net_pnl,
                                  COUNT(*)                  AS closed_lots,
                                  SUM(CASE WHEN r.net_pnl > 0 THEN 1 ELSE 0 END) AS wins
                           FROM realized_lot r JOIN trade s ON s.id = r.sell_trade_id
                           GROUP BY s.session_date) l ON l.session_date = d.session_date""");

        // Equity: the last recorded cash balance if there is one on or before the
        // day, otherwise cumulative net P&L on its own. Both are shown, because a
        // curve built only from P&L is not the same claim as a real balance.
        ddl.add("""
                CREATE VIEW v_equity_curve AS
                SELECT p.session_date AS session_date,
                       (SELECT SUM(net_pnl) FROM v_daily_pnl x WHERE x.session_date <= p.session_date)
                                      AS realized_net_cumulative,
                       (SELECT cash FROM account_balance a
                         WHERE a.session_date <= p.session_date
                         ORDER BY a.session_date DESC LIMIT 1) AS recorded_cash,
                       (SELECT a.session_date FROM account_balance a
                         WHERE a.session_date <= p.session_date
                         ORDER BY a.session_date DESC LIMIT 1) AS cash_as_of
                FROM v_daily_pnl p""");

        ddl.add("""
                CREATE VIEW v_daily_candles AS
                SELECT t.session_date AS session_date,
                       i.symbol       AS symbol,
                       t.first_candle_ts AS ts_epoch,
                       t.open, t.high, t.low, t.close, t.volume
                FROM trading_day t JOIN instrument i ON i.id = t.instrument_id""");

        ddl.add("""
                CREATE VIEW v_weekly_candles AS
                WITH ranked AS (
                  SELECT i.symbol AS symbol,
                         strftime('%Y-%W', t.session_date) AS week,
                         t.session_date, t.first_candle_ts, t.open, t.high, t.low, t.close, t.volume,
                         ROW_NUMBER() OVER (PARTITION BY i.symbol, strftime('%Y-%W', t.session_date)
                                            ORDER BY t.session_date)      AS first_in_week,
                         ROW_NUMBER() OVER (PARTITION BY i.symbol, strftime('%Y-%W', t.session_date)
                                            ORDER BY t.session_date DESC) AS last_in_week
                  FROM trading_day t JOIN instrument i ON i.id = t.instrument_id)
                SELECT symbol,
                       week,
                       MIN(session_date)                                        AS session_date,
                       MIN(first_candle_ts)                                     AS ts_epoch,
                       MAX(CASE WHEN first_in_week = 1 THEN open END)           AS open,
                       MAX(high)                                                AS high,
                       MIN(low)                                                 AS low,
                       MAX(CASE WHEN last_in_week = 1 THEN close END)           AS close,
                       SUM(volume)                                              AS volume
                FROM ranked GROUP BY symbol, week""");

        ddl.add("""
                CREATE VIEW v_trade_markers AS
                SELECT t.executed_ts AS ts_epoch,
                       t.session_date AS session_date,
                       i.symbol       AS symbol,
                       t.side         AS side,
                       t.product      AS product,
                       t.quantity     AS quantity,
                       t.price        AS price,
                       t.quantity * t.price AS bet_amount
                FROM trade t JOIN instrument i ON i.id = t.instrument_id""");

        // Frequency of each stated reason, and whether trades taken for that
        // reason actually made money.
        ddl.add("""
                CREATE VIEW v_reason_frequency AS
                SELECT r.reason_code   AS reason_code,
                       r.reason_source AS reason_source,
                       t.side          AS side,
                       t.session_date  AS session_date,
                       COUNT(*)        AS occurrences,
                       SUM(t.quantity * t.price) AS bet_amount,
                       (SELECT COALESCE(SUM(l.net_pnl), 0) FROM realized_lot l
                         WHERE l.buy_trade_id = t.id OR l.sell_trade_id = t.id) AS net_pnl
                FROM trade_reason r JOIN trade t ON t.id = r.trade_id
                GROUP BY r.reason_code, r.reason_source, t.side, t.session_date""");
        return ddl;
    }



    /**
     * v5: the intraday view the dashboards need to show a session at the
     * resolution it was actually analysed at.
     *
     * <p>Daily bars cannot show a window that opened at 09:16 and closed at
     * 09:33 - the top-3 windows only exist at minute resolution, so marking
     * them needs the minute candles.
     */
    private List<String> v5() {
        List<String> ddl = new ArrayList<>();

        // The exchange's local date for each candle. Timestamps are stored UTC;
        // IST is UTC+5:30, matching the session_date written by ingestion.
        ddl.add("""
                CREATE VIEW v_intraday_candles AS
                SELECT i.symbol            AS symbol,
                       c.ts_epoch          AS ts_epoch,
                       c.interval_minutes  AS interval_minutes,
                       date(c.ts_epoch, 'unixepoch', '+5 hours', '+30 minutes') AS session_date,
                       c.open, c.high, c.low, c.close, c.volume
                FROM candle c JOIN instrument i ON i.id = c.instrument_id""");

        // The Part 1 deliverable, in a shape a chart can plot: one row per
        // window, carrying both ends so entry and exit can be marked separately.
        ddl.add("""
                CREATE VIEW v_opportunity_markers AS
                SELECT i.symbol             AS symbol,
                       t.session_date       AS session_date,
                       o.detector_version   AS detector_version,
                       o.rank               AS rank,
                       o.entry_ts, o.exit_ts,
                       o.entry_price, o.exit_price,
                       o.gain_pct, o.duration_minutes
                FROM gain_opportunity o
                JOIN trading_day t ON t.id = o.trading_day_id
                JOIN instrument i  ON i.id = t.instrument_id""");
        return ddl;
    }



    /**
     * v6: the day-to-day trend indicators.
     *
     * <p>Each is a genuine indicator with a stated definition, not a label. Two
     * caveats live in the SQL rather than in a comment somewhere else: averages
     * are null until their window is actually full, so a 50-day average never
     * shows a 12-day one wearing its name; and RSI is the simple-average
     * (Cutler) variant rather than Wilder's recursive smoothing, which a view
     * cannot express.
     */
    private List<String> v6() {
        List<String> ddl = new ArrayList<>();

        ddl.add("""
                CREATE VIEW v_symbol_trend AS
                SELECT symbol, session_date, ts_epoch, open, high, low, close, volume,
                       day_change_pct, sma5, sma20, sma50, rsi14,
                       CASE WHEN sma20 IS NULL THEN NULL
                            WHEN close > sma20 AND sma5 > sma20 THEN 2
                            WHEN close < sma20 AND sma5 < sma20 THEN 0
                            ELSE 1 END AS trend_score
                FROM (
                  SELECT symbol, session_date, ts_epoch, open, high, low, close, volume,
                         day_change_pct,
                         CASE WHEN COUNT(close) OVER w5  < 5  THEN NULL
                              ELSE AVG(close) OVER w5  END AS sma5,
                         CASE WHEN COUNT(close) OVER w20 < 20 THEN NULL
                              ELSE AVG(close) OVER w20 END AS sma20,
                         CASE WHEN COUNT(close) OVER w50 < 50 THEN NULL
                              ELSE AVG(close) OVER w50 END AS sma50,
                         CASE WHEN COUNT(gain) OVER w14 < 14 THEN NULL
                              WHEN AVG(loss) OVER w14 = 0 THEN 100.0
                              ELSE 100.0 - 100.0 / (1 + (AVG(gain) OVER w14) / (AVG(loss) OVER w14))
                         END AS rsi14
                  FROM (
                    SELECT i.symbol AS symbol, t.session_date AS session_date,
                           t.first_candle_ts AS ts_epoch,
                           t.open, t.high, t.low, t.close, t.volume, t.day_change_pct,
                           MAX(t.close - LAG(t.close) OVER p, 0) AS gain,
                           MAX(LAG(t.close) OVER p - t.close, 0) AS loss
                    FROM trading_day t JOIN instrument i ON i.id = t.instrument_id
                    WINDOW p AS (PARTITION BY i.symbol ORDER BY t.session_date)
                  )
                  WINDOW w5  AS (PARTITION BY symbol ORDER BY session_date
                                 ROWS BETWEEN 4 PRECEDING AND CURRENT ROW),
                         w14 AS (PARTITION BY symbol ORDER BY session_date
                                 ROWS BETWEEN 13 PRECEDING AND CURRENT ROW),
                         w20 AS (PARTITION BY symbol ORDER BY session_date
                                 ROWS BETWEEN 19 PRECEDING AND CURRENT ROW),
                         w50 AS (PARTITION BY symbol ORDER BY session_date
                                 ROWS BETWEEN 49 PRECEDING AND CURRENT ROW)
                )""");

        // Classic floor-trader pivots from the previous session, plus the
        // rolling extremes price has actually had to fight through.
        ddl.add("""
                CREATE VIEW v_support_resistance AS
                SELECT symbol, session_date, ts_epoch, close,
                       pivot,
                       2 * pivot - prev_low                AS r1,
                       pivot + (prev_high - prev_low)      AS r2,
                       2 * pivot - prev_high               AS s1,
                       pivot - (prev_high - prev_low)      AS s2,
                       high_20, low_20, high_60, low_60
                FROM (
                  SELECT i.symbol AS symbol, t.session_date AS session_date,
                         t.first_candle_ts AS ts_epoch, t.close,
                         (LAG(t.high) OVER p + LAG(t.low) OVER p + LAG(t.close) OVER p) / 3.0 AS pivot,
                         LAG(t.high) OVER p AS prev_high,
                         LAG(t.low)  OVER p AS prev_low,
                         MAX(t.high) OVER w20 AS high_20,
                         MIN(t.low)  OVER w20 AS low_20,
                         MAX(t.high) OVER w60 AS high_60,
                         MIN(t.low)  OVER w60 AS low_60
                  FROM trading_day t JOIN instrument i ON i.id = t.instrument_id
                  WINDOW p   AS (PARTITION BY i.symbol ORDER BY t.session_date),
                         w20 AS (PARTITION BY i.symbol ORDER BY t.session_date
                                 ROWS BETWEEN 19 PRECEDING AND CURRENT ROW),
                         w60 AS (PARTITION BY i.symbol ORDER BY t.session_date
                                 ROWS BETWEEN 59 PRECEDING AND CURRENT ROW)
                )""");

        // Breadth: how much of the tracked universe rose. The oldest session has
        // no prior close, so it contributes nothing and is excluded.
        ddl.add("""
                CREATE VIEW v_market_breadth AS
                SELECT session_date,
                       MIN(first_candle_ts)                                        AS ts_epoch,
                       COUNT(*)                                                    AS symbols,
                       SUM(CASE WHEN day_change_pct > 0 THEN 1 ELSE 0 END)         AS advancing,
                       SUM(CASE WHEN day_change_pct < 0 THEN 1 ELSE 0 END)         AS declining,
                       100.0 * SUM(CASE WHEN day_change_pct > 0 THEN 1 ELSE 0 END)
                             / COUNT(*)                                            AS advancing_pct,
                       AVG(day_change_pct)                                         AS mean_change_pct
                FROM trading_day
                WHERE day_change_pct IS NOT NULL
                GROUP BY session_date""");

        /*
         * Beta against an equal-weighted basket of the tracked symbols, because
         * no index series is stored. That is a proxy for the market, not NIFTY -
         * the number is comparable between these symbols but not with a
         * published beta.
         */
        ddl.add("""
                CREATE VIEW v_symbol_beta AS
                SELECT s.symbol                                                       AS symbol,
                       COUNT(*)                                                       AS sessions,
                       (COUNT(*) * SUM(s.sret * m.mean_change_pct)
                          - SUM(s.sret) * SUM(m.mean_change_pct))
                       / NULLIF(COUNT(*) * SUM(m.mean_change_pct * m.mean_change_pct)
                          - SUM(m.mean_change_pct) * SUM(m.mean_change_pct), 0)       AS beta
                FROM (SELECT i.symbol AS symbol, t.session_date AS session_date,
                             t.day_change_pct AS sret
                      FROM trading_day t JOIN instrument i ON i.id = t.instrument_id
                      WHERE t.day_change_pct IS NOT NULL) s
                JOIN v_market_breadth m ON m.session_date = s.session_date
                GROUP BY s.symbol""");
        return ddl;
    }



    /**
     * v7: derive the daily change from the close series instead of reading the
     * stored column.
     *
     * <p>{@code trading_day.day_change_pct} is filled at ingest time from
     * whatever previous close was already in the database, so it is null when a
     * session was written before the one preceding it - an artefact of backfill
     * order. Breadth and beta describe the market and must not depend on the
     * order rows happened to arrive in, so they now compute the change with
     * LAG over the stored closes.
     */
    private List<String> v7() {
        List<String> ddl = new ArrayList<>();
        ddl.add("DROP VIEW IF EXISTS v_symbol_beta");
        ddl.add("DROP VIEW IF EXISTS v_market_breadth");

        ddl.add("""
                CREATE VIEW v_daily_change AS
                SELECT symbol, session_date, ts_epoch, close, change_pct
                FROM (
                  SELECT i.symbol AS symbol, t.session_date AS session_date,
                         t.first_candle_ts AS ts_epoch, t.close AS close,
                         CASE WHEN LAG(t.close) OVER p IS NULL OR LAG(t.close) OVER p = 0 THEN NULL
                              ELSE (t.close - LAG(t.close) OVER p) / LAG(t.close) OVER p * 100.0
                         END AS change_pct
                  FROM trading_day t JOIN instrument i ON i.id = t.instrument_id
                  WINDOW p AS (PARTITION BY i.symbol ORDER BY t.session_date)
                )
                WHERE change_pct IS NOT NULL""");

        ddl.add("""
                CREATE VIEW v_market_breadth AS
                SELECT session_date,
                       MIN(ts_epoch)                                        AS ts_epoch,
                       COUNT(*)                                             AS symbols,
                       SUM(CASE WHEN change_pct > 0 THEN 1 ELSE 0 END)      AS advancing,
                       SUM(CASE WHEN change_pct < 0 THEN 1 ELSE 0 END)      AS declining,
                       100.0 * SUM(CASE WHEN change_pct > 0 THEN 1 ELSE 0 END)
                             / COUNT(*)                                     AS advancing_pct,
                       AVG(change_pct)                                      AS mean_change_pct
                FROM v_daily_change
                GROUP BY session_date""");

        ddl.add("""
                CREATE VIEW v_symbol_beta AS
                SELECT c.symbol                                                        AS symbol,
                       COUNT(*)                                                        AS sessions,
                       (COUNT(*) * SUM(c.change_pct * m.mean_change_pct)
                          - SUM(c.change_pct) * SUM(m.mean_change_pct))
                       / NULLIF(COUNT(*) * SUM(m.mean_change_pct * m.mean_change_pct)
                          - SUM(m.mean_change_pct) * SUM(m.mean_change_pct), 0)        AS beta
                FROM v_daily_change c
                JOIN v_market_breadth m ON m.session_date = c.session_date
                GROUP BY c.symbol""");
        return ddl;
    }



    /**
     * v8: staging for the live session.
     *
     * <p>The monitor writes what it has seen so far here on every tick, so the
     * dashboards can follow a session in progress instead of showing whatever
     * snapshot happened to be taken last. This is deliberately a separate table
     * from {@code candle}: rows here may be provisional - the newest candle is
     * still forming and its high, low and close will change - and provisional
     * data must never become the canonical record.
     *
     * <p>Consolidation at the close re-fetches the authoritative day into
     * {@code candle} and empties the staging rows it supersedes.
     */
    private List<String> v8() {
        List<String> ddl = new ArrayList<>();
        ddl.add("""
                CREATE TABLE live_candle (
                  instrument_id    INTEGER NOT NULL REFERENCES instrument(id),
                  interval_minutes INTEGER NOT NULL,
                  ts_epoch         INTEGER NOT NULL,
                  session_date     TEXT NOT NULL,
                  open REAL, high REAL, low REAL, close REAL, volume INTEGER,
                  provisional      INTEGER NOT NULL DEFAULT 0,
                  updated_at       INTEGER NOT NULL,
                  PRIMARY KEY (instrument_id, interval_minutes, ts_epoch)
                ) WITHOUT ROWID""");
        ddl.add("CREATE INDEX ix_live_candle_session ON live_candle (session_date)");

        /*
         * What the intraday panel reads: the settled tape, plus anything the
         * monitor has staged that has not been consolidated yet. Canonical rows
         * always win, so a consolidated session never shows two versions of the
         * same minute. `source` distinguishes them, and a still-forming candle
         * is labelled rather than quietly presented as settled.
         */
        ddl.add("""
                CREATE VIEW v_intraday_merged AS
                SELECT symbol, ts_epoch, session_date, interval_minutes,
                       open, high, low, close, volume, 'final' AS source
                FROM v_intraday_candles
                UNION ALL
                SELECT i.symbol, l.ts_epoch, l.session_date, l.interval_minutes,
                       l.open, l.high, l.low, l.close, l.volume,
                       CASE WHEN l.provisional = 1 THEN 'forming' ELSE 'live' END AS source
                FROM live_candle l
                JOIN instrument i ON i.id = l.instrument_id
                WHERE NOT EXISTS (
                      SELECT 1 FROM candle c
                      WHERE c.instrument_id = l.instrument_id
                        AND c.interval_minutes = l.interval_minutes
                        AND c.ts_epoch = l.ts_epoch)""");
        return ddl;
    }



    /**
     * v9: carry VWAP on the intraday view.
     *
     * <p>Volume-weighted average price is a running total within one session -
     * cumulative (typical price x volume) over cumulative volume, restarting
     * each morning. It is the benchmark a fill gets judged against, and the
     * event detector already keys VWAP_RECLAIM and VWAP_LOSS off it, so the
     * chart should be able to show the same line those events refer to.
     *
     * <p>Computed here rather than in panel SQL so there is one definition, and
     * partitioned by session so yesterday's volume never leaks into today's
     * average.
     */
    private List<String> v9() {
        List<String> ddl = new ArrayList<>();
        ddl.add("DROP VIEW IF EXISTS v_intraday_merged");
        ddl.add("""
                CREATE VIEW v_intraday_merged AS
                SELECT symbol, ts_epoch, session_date, interval_minutes,
                       open, high, low, close, volume, source,
                       SUM(((high + low + close) / 3.0) * volume) OVER w
                         / NULLIF(SUM(volume) OVER w, 0) AS vwap
                FROM (
                  SELECT symbol, ts_epoch, session_date, interval_minutes,
                         open, high, low, close, volume, 'final' AS source
                  FROM v_intraday_candles
                  UNION ALL
                  SELECT i.symbol, l.ts_epoch, l.session_date, l.interval_minutes,
                         l.open, l.high, l.low, l.close, l.volume,
                         CASE WHEN l.provisional = 1 THEN 'forming' ELSE 'live' END
                  FROM live_candle l
                  JOIN instrument i ON i.id = l.instrument_id
                  WHERE NOT EXISTS (
                        SELECT 1 FROM candle c
                        WHERE c.instrument_id = l.instrument_id
                          AND c.interval_minutes = l.interval_minutes
                          AND c.ts_epoch = l.ts_epoch)
                )
                WINDOW w AS (PARTITION BY symbol, session_date ORDER BY ts_epoch
                             ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW)""");
        return ddl;
    }



    /**
     * v10: the screening views, and somewhere to keep a real 52-week range.
     *
     * <p>The 52-week high and low deliberately live in their own table rather
     * than in {@code trading_day}. They come from daily-interval candles over a
     * year, and {@code trading_day} is keyed by interval - mixing a second
     * interval in would silently double every daily view, none of which filter
     * on it.
     */
    private List<String> v10() {
        List<String> ddl = new ArrayList<>();
        ddl.add("""
                CREATE TABLE symbol_week52 (
                  instrument_id INTEGER PRIMARY KEY REFERENCES instrument(id),
                  week52_high REAL,
                  week52_low  REAL,
                  sessions    INTEGER NOT NULL,
                  from_date   TEXT,
                  to_date     TEXT,
                  computed_at INTEGER NOT NULL
                )""");

        // Where price sits inside its own recent range, and how much value
        // actually changed hands. Only rows with a full ten-session window.
        ddl.add("""
                CREATE VIEW v_range_position AS
                SELECT symbol, session_date, ts_epoch, close,
                       high_10, low_10, turnover_10, avg_daily_turnover_10,
                       CASE WHEN high_10 > low_10
                            THEN (close - low_10) / (high_10 - low_10) * 100.0
                            ELSE NULL END AS pct_of_10d_range
                FROM (
                  SELECT i.symbol AS symbol, t.session_date AS session_date,
                         t.first_candle_ts AS ts_epoch, t.close AS close,
                         MAX(t.high) OVER w10            AS high_10,
                         MIN(t.low)  OVER w10            AS low_10,
                         SUM(t.close * t.volume) OVER w10 AS turnover_10,
                         AVG(t.close * t.volume) OVER w10 AS avg_daily_turnover_10,
                         COUNT(*) OVER w10               AS window_size
                  FROM trading_day t JOIN instrument i ON i.id = t.instrument_id
                  WINDOW w10 AS (PARTITION BY i.symbol ORDER BY t.session_date
                                 ROWS BETWEEN 9 PRECEDING AND CURRENT ROW)
                )
                WHERE window_size = 10""");

        /*
         * A ranking of how strong a stock's current setup looks, on the most
         * recent session. Every term is in percentage-ish units so they add
         * meaningfully:
         *
         *   distance above the 20-day average, in percent
         * + the last five sessions' return, in percent
         * + (RSI - 50) / 10, so RSI 70 contributes +2 and RSI 30 contributes -2
         * - an overbought penalty above RSI 75
         *
         * This describes momentum that already exists. It is not a forecast,
         * and nothing here knows anything about tomorrow.
         */
        ddl.add("""
                CREATE VIEW v_bullish_ranking AS
                SELECT symbol, session_date, ts_epoch, open, high, low, close, volume,
                       sma20, sma50, rsi14, trend_score, ret5, pct_above_sma20,
                       ROUND(pct_above_sma20 + ret5
                             + CASE WHEN rsi14 IS NULL THEN 0 ELSE (rsi14 - 50) / 10.0 END
                             - CASE WHEN rsi14 > 75 THEN (rsi14 - 75) / 5.0 ELSE 0 END, 3)
                       AS bullish_score
                FROM (
                  SELECT t.*,
                         CASE WHEN t.sma20 IS NULL OR t.sma20 = 0 THEN NULL
                              ELSE (t.close - t.sma20) / t.sma20 * 100.0 END AS pct_above_sma20,
                         CASE WHEN LAG(t.close, 5) OVER p IS NULL THEN NULL
                              ELSE (t.close - LAG(t.close, 5) OVER p)
                                   / LAG(t.close, 5) OVER p * 100.0 END      AS ret5,
                         ROW_NUMBER() OVER (PARTITION BY t.symbol
                                            ORDER BY t.session_date DESC)    AS recency
                  FROM v_symbol_trend t
                  WINDOW p AS (PARTITION BY t.symbol ORDER BY t.session_date)
                )
                WHERE recency = 1""");
        return ddl;
    }



    /**
     * v11: one row per symbol placing today's close in every range that matters.
     *
     * <p>Ten sessions says where a stock sits this fortnight; a year says
     * whether it is actually near a low. They answer different questions, so
     * both are carried side by side.
     *
     * <p>{@code week52_sessions} is exposed rather than hidden: a symbol with
     * only a few months of daily history has a "52-week" low that is really a
     * few-months low, and a screen should say so instead of implying a year.
     */
    private List<String> v11() {
        return List.of("""
                CREATE VIEW v_range_context AS
                WITH latest_close AS (
                  SELECT symbol, session_date, ts_epoch, close,
                         ROW_NUMBER() OVER (PARTITION BY symbol ORDER BY session_date DESC) AS rn
                  FROM v_symbol_trend),
                latest_range AS (
                  SELECT symbol, high_10, low_10, pct_of_10d_range, avg_daily_turnover_10,
                         ROW_NUMBER() OVER (PARTITION BY symbol ORDER BY session_date DESC) AS rn
                  FROM v_range_position)
                SELECT c.symbol                          AS symbol,
                       c.session_date                    AS session_date,
                       c.ts_epoch                        AS ts_epoch,
                       c.close                           AS close,
                       r.high_10, r.low_10, r.pct_of_10d_range, r.avg_daily_turnover_10,
                       w.week52_high, w.week52_low,
                       w.sessions                        AS week52_sessions,
                       CASE WHEN w.week52_high > w.week52_low
                            THEN (c.close - w.week52_low)
                                 / (w.week52_high - w.week52_low) * 100.0
                            ELSE NULL END                AS pct_of_52w_range
                FROM latest_close c
                LEFT JOIN latest_range r ON r.symbol = c.symbol AND r.rn = 1
                LEFT JOIN instrument i   ON i.symbol = c.symbol
                LEFT JOIN symbol_week52 w ON w.instrument_id = i.id
                WHERE c.rn = 1""");
    }



    /**
     * v12: stage the windows found so far, the way candles already are.
     *
     * <p>{@code gain_opportunity} is only ever written by ingestion, so a
     * session ingested at 09:40 kept a top-3 covering 25 minutes for the rest of
     * the day while the chart beneath it ran on live. The monitor was already
     * recomputing the windows every tick for its own display and throwing the
     * result away.
     *
     * <p>Unlike candles, staged windows <em>win</em> over the stored ones while
     * they exist. For a candle the canonical tape is authoritative for the
     * minutes it covers; for a window the staged version simply covers more of
     * the session, and a top-3 over 25 minutes is not a better answer than one
     * over five hours. Consolidation clears staging, after which the stored
     * rows are the whole day and win by default.
     */
    private List<String> v12() {
        List<String> ddl = new ArrayList<>();
        ddl.add("""
                CREATE TABLE live_opportunity (
                  instrument_id    INTEGER NOT NULL REFERENCES instrument(id),
                  session_date     TEXT NOT NULL,
                  detector_version TEXT NOT NULL,
                  rank             INTEGER NOT NULL,
                  entry_ts INTEGER NOT NULL, exit_ts INTEGER NOT NULL,
                  entry_price REAL NOT NULL, exit_price REAL NOT NULL,
                  gain_pct REAL NOT NULL, duration_minutes INTEGER NOT NULL,
                  updated_at INTEGER NOT NULL,
                  PRIMARY KEY (instrument_id, session_date, detector_version, rank)
                ) WITHOUT ROWID""");
        ddl.add("DROP VIEW IF EXISTS v_opportunity_markers");
        ddl.add("""
                CREATE VIEW v_opportunity_markers AS
                SELECT i.symbol AS symbol, l.session_date, l.detector_version, l.rank,
                       l.entry_ts, l.exit_ts, l.entry_price, l.exit_price,
                       l.gain_pct, l.duration_minutes, 'live' AS source
                FROM live_opportunity l
                JOIN instrument i ON i.id = l.instrument_id
                UNION ALL
                SELECT i.symbol, t.session_date, o.detector_version, o.rank,
                       o.entry_ts, o.exit_ts, o.entry_price, o.exit_price,
                       o.gain_pct, o.duration_minutes, 'final' AS source
                FROM gain_opportunity o
                JOIN trading_day t ON t.id = o.trading_day_id
                JOIN instrument i  ON i.id = t.instrument_id
                WHERE NOT EXISTS (
                      SELECT 1 FROM live_opportunity l
                      WHERE l.instrument_id = t.instrument_id
                        AND l.session_date = t.session_date
                        AND l.detector_version = o.detector_version)""");
        return ddl;
    }


    /**
     * v13: the balance as the broker reports it, instead of a number typed in
     * once and carried forward. The old columns keep their meaning - {@code cash}
     * is still the credit balance, {@code invested} still what is held - and the
     * new ones record the parts that only a broker can tell you: how much of the
     * cash is blocked as margin, and what the holdings were marked at.
     */
    private List<String> v13() {
        List<String> ddl = new ArrayList<>();
        ddl.add("ALTER TABLE account_balance ADD COLUMN margin_used REAL");
        ddl.add("ALTER TABLE account_balance ADD COLUMN available REAL");
        ddl.add("ALTER TABLE account_balance ADD COLUMN collateral REAL");
        ddl.add("ALTER TABLE account_balance ADD COLUMN unpriced_holdings INTEGER");
        ddl.add("ALTER TABLE account_balance ADD COLUMN fetched_at INTEGER");

        // The positions behind `invested`, so the account value can be audited
        // rather than taken on faith. One row per holding per day.
        ddl.add("""
                CREATE TABLE account_holding (
                  session_date  TEXT NOT NULL,
                  symbol        TEXT NOT NULL,
                  isin          TEXT,
                  quantity      REAL NOT NULL,
                  average_price REAL NOT NULL,
                  last_price    REAL,
                  market_value  REAL NOT NULL,
                  unrealised    REAL,
                  recorded_at   INTEGER NOT NULL,
                  PRIMARY KEY (session_date, symbol)
                ) WITHOUT ROWID""");

        // What the account is worth, taken from the broker. `total` is cash plus
        // holdings at market - not a starting balance plus realised P&L, which is
        // what the equity curve does and why the two can legitimately disagree.
        ddl.add("""
                CREATE VIEW v_account_value AS
                SELECT session_date,
                       cash                                   AS cash,
                       COALESCE(margin_used, 0)               AS margin_used,
                       COALESCE(available, cash)              AS available,
                       COALESCE(collateral, 0)                AS collateral,
                       COALESCE(invested, 0)                  AS holdings_value,
                       COALESCE(total, cash + COALESCE(invested, 0)) AS total,
                       COALESCE(unpriced_holdings, 0)         AS unpriced_holdings,
                       source,
                       fetched_at,
                       recorded_at
                FROM account_balance""");

        // The curve the overview draws. Days come from both sides, because a
        // balance is worth reading on a day with no trades and a trade can land
        // on a day the balance was never read - keying off either alone drops
        // rows. `account_value` prefers that day's reading, falls back to the
        // most recent one, and only reaches for cumulative P&L before the first
        // reading exists. `basis` names the provenance - 'broker' or 'manual'
        // for that day's own reading, 'carried' for an older one, 'derived' for
        // P&L alone - so a mixed line is never mistaken for one claim.
        ddl.add("""
                CREATE VIEW v_account_equity AS
                WITH days AS (
                  SELECT session_date FROM v_daily_pnl
                  UNION
                  SELECT session_date FROM account_balance
                )
                SELECT d.session_date AS session_date,
                       (SELECT SUM(p.net_pnl) FROM v_daily_pnl p
                         WHERE p.session_date <= d.session_date)   AS realized_net_cumulative,
                       a.cash                                      AS broker_cash,
                       a.holdings_value                            AS broker_holdings,
                       a.total                                     AS broker_total,
                       COALESCE(a.total,
                                (SELECT b.total FROM v_account_value b
                                  WHERE b.session_date <= d.session_date
                                  ORDER BY b.session_date DESC LIMIT 1),
                                (SELECT SUM(p.net_pnl) FROM v_daily_pnl p
                                  WHERE p.session_date <= d.session_date)) AS account_value,
                       CASE WHEN a.total IS NOT NULL THEN a.source
                            WHEN EXISTS (SELECT 1 FROM v_account_value b
                                          WHERE b.session_date <= d.session_date) THEN 'carried'
                            ELSE 'derived' END                      AS basis
                FROM days d
                LEFT JOIN v_account_value a ON a.session_date = d.session_date""");

        // Holdings as of the most recent day they were recorded, biggest first.
        ddl.add("""
                CREATE VIEW v_current_holdings AS
                SELECT h.session_date, h.symbol, h.quantity, h.average_price, h.last_price,
                       h.market_value, h.unrealised,
                       CASE WHEN h.last_price IS NULL OR h.average_price <= 0 THEN NULL
                            ELSE (h.last_price - h.average_price) * 100.0 / h.average_price
                       END AS unrealised_pct
                FROM account_holding h
                WHERE h.session_date = (SELECT MAX(session_date) FROM account_holding)""");
        return ddl;
    }


    /** v3: liveness, so a silently dead daemon is detectable. */
    private List<String> v3() {
        return List.of("""
                CREATE TABLE monitor_heartbeat (
                  id INTEGER PRIMARY KEY CHECK (id = 1),
                  session_date TEXT,
                  last_tick_epoch INTEGER NOT NULL,
                  symbols_tracked INTEGER,
                  degraded INTEGER NOT NULL DEFAULT 0,
                  note TEXT
                )""");
    }

    /** v2: the trade journal and everything derived from it. */
    private List<String> v2() {
        List<String> ddl = new ArrayList<>();
        ddl.add("""
                CREATE TABLE trade (
                  id INTEGER PRIMARY KEY,
                  instrument_id INTEGER NOT NULL REFERENCES instrument(id),
                  broker_trade_id TEXT NOT NULL UNIQUE,
                  order_id TEXT,
                  session_date TEXT NOT NULL,
                  executed_ts INTEGER NOT NULL,
                  side TEXT NOT NULL,
                  quantity INTEGER NOT NULL,
                  price REAL NOT NULL,
                  product TEXT NOT NULL,
                  charges_total REAL,
                  charges_json TEXT,
                  charges_source TEXT NOT NULL,
                  source TEXT NOT NULL,
                  imported_at INTEGER NOT NULL,
                  notes TEXT
                )""");
        ddl.add("CREATE INDEX ix_trade_session ON trade (session_date, instrument_id)");
        ddl.add("""
                CREATE TABLE realized_lot (
                  id INTEGER PRIMARY KEY,
                  instrument_id INTEGER NOT NULL REFERENCES instrument(id),
                  buy_trade_id INTEGER NOT NULL REFERENCES trade(id),
                  sell_trade_id INTEGER NOT NULL REFERENCES trade(id),
                  product TEXT NOT NULL,
                  quantity INTEGER NOT NULL,
                  buy_price REAL NOT NULL,
                  sell_price REAL NOT NULL,
                  opened_ts INTEGER NOT NULL,
                  closed_ts INTEGER NOT NULL,
                  holding_minutes INTEGER NOT NULL,
                  gross_pnl REAL NOT NULL,
                  charges_allocated REAL NOT NULL,
                  net_pnl REAL NOT NULL,
                  return_pct REAL NOT NULL,
                  UNIQUE (buy_trade_id, sell_trade_id)
                )""");
        ddl.add("CREATE INDEX ix_lot_closed ON realized_lot (closed_ts)");
        ddl.add("""
                CREATE TABLE open_position (
                  instrument_id INTEGER NOT NULL REFERENCES instrument(id),
                  product TEXT NOT NULL,
                  quantity INTEGER NOT NULL,
                  avg_cost REAL NOT NULL,
                  opened_ts INTEGER NOT NULL,
                  last_updated INTEGER NOT NULL,
                  PRIMARY KEY (instrument_id, product)
                )""");
        ddl.add("""
                CREATE TABLE pnl_period (
                  id INTEGER PRIMARY KEY,
                  period_type TEXT NOT NULL,
                  period_start TEXT NOT NULL,
                  period_end TEXT NOT NULL,
                  instrument_id INTEGER,
                  product TEXT,
                  trades INTEGER NOT NULL,
                  closed_lots INTEGER NOT NULL,
                  wins INTEGER NOT NULL,
                  losses INTEGER NOT NULL,
                  win_rate REAL,
                  gross_pnl REAL NOT NULL,
                  charges REAL NOT NULL,
                  net_pnl REAL NOT NULL,
                  turnover REAL NOT NULL,
                  charges_pct_turnover REAL,
                  avg_win REAL, avg_loss REAL, profit_factor REAL,
                  best_lot_pnl REAL, worst_lot_pnl REAL,
                  unrealized_end REAL,
                  computed_at INTEGER NOT NULL,
                  UNIQUE (period_type, period_start, instrument_id, product)
                )""");
        ddl.add("""
                CREATE TABLE trade_attribution (
                  trade_id INTEGER PRIMARY KEY REFERENCES trade(id),
                  gain_opportunity_id INTEGER REFERENCES gain_opportunity(id),
                  alert_log_id INTEGER REFERENCES alert_log(id),
                  entry_lag_minutes INTEGER,
                  capture_pct REAL
                )""");
        return ddl;
    }

    /**
     * v14: short- and medium-term moving averages on the intraday view.
     *
     * <p>VWAP says where the day's money changed hands; it says nothing about
     * which way the last few minutes are pointing. These two lines do, and the
     * pair is the point: 10 minutes is short enough to turn with a move, 60 is
     * the hour that says whether that move is with or against the session.
     *
     * <p>The periods are bar counts, and the tape is 1-minute throughout, so a
     * period is a minute. Resample the candles and the names stop being true.
     *
     * <p>Two caveats carried over from the daily trend view. Averages stay null
     * until their window is genuinely full, so the 60-minute line never shows a
     * 12-minute one wearing its name - the first hour of a session has no
     * {@code sma60}, which is correct rather than missing. And these are simple
     * averages, not exponential: an EMA is recursive and a view cannot express
     * it, the same reason {@code v_symbol_trend} carries Cutler's RSI rather
     * than Wilder's.
     *
     * <p>Partitioned by session like VWAP, so the first minute of the day
     * averages today's prices only and never drags yesterday's close in.
     */
    private List<String> v14() {
        List<String> ddl = new ArrayList<>();
        ddl.add("DROP VIEW IF EXISTS v_intraday_merged");
        ddl.add("""
                CREATE VIEW v_intraday_merged AS
                SELECT symbol, ts_epoch, session_date, interval_minutes,
                       open, high, low, close, volume, source, vwap, sma10, sma60,
                       CASE WHEN sma60 IS NULL THEN NULL
                            WHEN close > sma60 AND sma10 > sma60 THEN 2
                            WHEN close < sma60 AND sma10 < sma60 THEN 0
                            ELSE 1 END AS ma_trend
                FROM (
                  SELECT symbol, ts_epoch, session_date, interval_minutes,
                         open, high, low, close, volume, source,
                         SUM(((high + low + close) / 3.0) * volume) OVER w
                           / NULLIF(SUM(volume) OVER w, 0) AS vwap,
                         CASE WHEN COUNT(close) OVER w10 < 10 THEN NULL
                              ELSE AVG(close) OVER w10 END AS sma10,
                         CASE WHEN COUNT(close) OVER w60 < 60 THEN NULL
                              ELSE AVG(close) OVER w60 END AS sma60
                  FROM (
                    SELECT symbol, ts_epoch, session_date, interval_minutes,
                           open, high, low, close, volume, 'final' AS source
                    FROM v_intraday_candles
                    UNION ALL
                    SELECT i.symbol, l.ts_epoch, l.session_date, l.interval_minutes,
                           l.open, l.high, l.low, l.close, l.volume,
                           CASE WHEN l.provisional = 1 THEN 'forming' ELSE 'live' END
                    FROM live_candle l
                    JOIN instrument i ON i.id = l.instrument_id
                    WHERE NOT EXISTS (
                          SELECT 1 FROM candle c
                          WHERE c.instrument_id = l.instrument_id
                            AND c.interval_minutes = l.interval_minutes
                            AND c.ts_epoch = l.ts_epoch)
                  )
                  WINDOW w AS (PARTITION BY symbol, session_date ORDER BY ts_epoch
                               ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW),
                         w10 AS (PARTITION BY symbol, session_date ORDER BY ts_epoch
                                 ROWS BETWEEN 9 PRECEDING AND CURRENT ROW),
                         w60 AS (PARTITION BY symbol, session_date ORDER BY ts_epoch
                                 ROWS BETWEEN 59 PRECEDING AND CURRENT ROW)
                )""");
        return ddl;
    }

    /**
     * v15: where price sits inside its own range, as a series rather than a
     * single reading.
     *
     * <p>{@code v_range_context} already answers "how far through its range is
     * this stock" but only for the latest session, so the number can be read
     * and not watched. The same arithmetic over every session is what shows a
     * stock grinding toward its highs, or sliding, over weeks.
     *
     * <p>Two horizons, both scaled 0-100 so they share an axis honestly: the
     * ten-day window from {@code v_range_position}, and the 52-week band.
     *
     * <p>The 52-week half carries a caveat the panel has to repeat. The band
     * comes from {@code symbol_week52}, which is a stored snapshot refreshed by
     * hand ({@code DailyAnalysisMain week52}) - no scheduled job touches it. It
     * is therefore fixed, not rolling: a close after {@code week52_as_of} can
     * sit outside the band it is measured against, and read below 0 or above
     * 100. That is a stale band, not a data error, which is why the as-of date
     * is carried here rather than left for someone to go and look up.
     */
    private List<String> v15() {
        List<String> ddl = new ArrayList<>();
        ddl.add("""
                CREATE VIEW v_range_history AS
                SELECT i.symbol            AS symbol,
                       t.session_date      AS session_date,
                       t.first_candle_ts   AS ts_epoch,
                       t.close             AS close,
                       w.week52_low        AS week52_low,
                       w.week52_high       AS week52_high,
                       w.to_date           AS week52_as_of,
                       CASE WHEN w.week52_high > w.week52_low
                            THEN (t.close - w.week52_low)
                                 / (w.week52_high - w.week52_low) * 100.0
                            ELSE NULL END  AS pct_of_52w_range,
                       r.pct_of_10d_range  AS pct_of_10d_range
                FROM trading_day t
                JOIN instrument i            ON i.id = t.instrument_id
                LEFT JOIN symbol_week52 w    ON w.instrument_id = i.id
                LEFT JOIN v_range_position r ON r.symbol = i.symbol
                                            AND r.session_date = t.session_date""");
        return ddl;
    }
}
