-- The Watchlist: the stocks ticked in a Watch column on Setups, CAN SLIM and Wedge Pop.
--
-- Kept in a file of its own, data/watchlist/watchlist.db, because Grafana writes it: its Watchlist datasource is the
-- only one allowed to (query_only(0)), and data/stock-analyzer.db stays read-only to every dashboard. run-local.sh
-- creates it; with docker compose, create it once with: sqlite3 data/watchlist/watchlist.db < grafana/watchlist.sql
PRAGMA journal_mode = WAL;

CREATE TABLE IF NOT EXISTS watchlist (
  symbol     TEXT PRIMARY KEY,
  watched    INTEGER NOT NULL,  -- 1 on the list; 0 taken off (the row stays, for its stamp)
  added_at   INTEGER NOT NULL,  -- when it was last put on, epoch seconds
  changed_at INTEGER NOT NULL,  -- when it last changed, epoch seconds
  nonce      INTEGER NOT NULL   -- the last change's stamp: the page's time (ms) when its link was drawn
);
