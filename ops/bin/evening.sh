#!/usr/bin/env bash
# 15:35 IST, weekdays, right after the close. The day's batch.
#
# Order matters, and it is the whole point of this script:
#   0. consolidate             - re-fetch the now-complete day and clear staging
#   1. ingest the session      - writes trading_day + the top-3 windows
#   1b. write the shortlist    - the Watchlist's picks, kept so the page can score them on the next session
#   2. score yesterday's calls - needs the completed tape from step 1
#   3. import fills            - matches lots and attributes reasons
#   3b. review fills           - why each fill was taken, against the setups and stops from before it
#   4. capture                 - compares 3 against 1, so it must come last
#   5. balance                 - what the broker says the account now holds
#   6. print the day           - what you actually read
#   7. CAN SLIM scan           - needs the day's closing daily bar, so after the close
#   8. Market Watch            - the indices' members and own bars, the span of bars the scan's 400 days leave
#                                short, and the market's breadth
#   9. Wedge Pop               - reads every stock's daily bars, so after the scan and Market Watch have stored them
#   9b. Stage 2                - the top 200 by MDT and MDT30 over stacked EMAs, from the same bars
#  10. stop losses             - the stops for the held shares in the next session, from the day's bars; notified
#
# Every step is idempotent. If the daemon already reconciled the session, step 1
# finds nothing missing and does nothing; if the daemon never ran, step 1 is what
# saves the day.

source "$(dirname "${BASH_SOURCE[0]}")/common.sh"

# logs/evening/evening-YYYY-MM-DD.log (the steps and their reports) and .err.log (the Java logging), one pair a day.
# Run by hand from a terminal it prints to the screen instead.
use_dated_logs evening

SESSION_DATE="${1:-$(date '+%F')}"
MONTH="${SESSION_DATE:0:7}"

log "evening batch for $SESSION_DATE"

# The market-day daemon reconciles the session at 15:32 and exits a minute or so later. Starting while it still runs
# would put two JVMs on the broker's rate limits and the database's write lock at once, so after the close wait for
# it - up to DAEMON_WAIT_MINUTES (default 20) - and go ahead regardless after that: a stuck daemon must not cost the
# day's batch. Before the close (a run by hand) there is nothing to wait for: the daemon runs all session.
if (( 10#$(date +%H%M) >= 1530 )) && pgrep -f com.stockanalyzer.MarketDayDaemon >/dev/null; then
  log "waiting for the market-day daemon to finish the close"
  wait_limit=$(( $(date +%s) + ${DAEMON_WAIT_MINUTES:-20} * 60 ))
  while pgrep -f com.stockanalyzer.MarketDayDaemon >/dev/null; do
    if (( $(date +%s) >= wait_limit )); then
      log "the market-day daemon is still running after ${DAEMON_WAIT_MINUTES:-20} minutes; going ahead anyway"
      break
    fi
    sleep 15
  done
fi

# Usually a no-op: the daemon consolidates and clears its own staging when it
# shuts down at the close. This is the safety net for the days it did not run -
# machine asleep, a crash, or a SIGKILL that skipped its shutdown - and costs
# nothing when there is nothing to do.
run_step "consolidate live session" com.stockanalyzer.DailyAnalysisMain consolidate \
    --date "$SESSION_DATE"
run_step "ingest session" com.stockanalyzer.DailyAnalysisMain daily --date "$SESSION_DATE"
# Writes down tonight's Watchlist shortlist (the highest trend scores among complete sessions) so the page can
# score it against the session that follows. It reads only what the ingest above has stored, so it sits
# straight after it and never waits on the slow CAN SLIM scan at the end.
run_step "log watchlist shortlist" com.stockanalyzer.DailyAnalysisMain watchlist --date "$SESSION_DATE"
run_step "score predictions" com.stockanalyzer.DailyAnalysisMain evaluate --date "$SESSION_DATE"
run_step "import fills" com.stockanalyzer.TradeJournalMain trades import --broker \
    --from "$SESSION_DATE" --to "$SESSION_DATE"
# Why each fill was taken, for Account Overview: read against the scans' runs and the stops from before the fill, all
# of which are in by now (the day's own scans run later, for tomorrow's fills).
run_step "review fills" com.stockanalyzer.TradeJournalMain trades review
# The notes written on the Grafana charts live in Grafana's own file; keep a copy with the journal. Harmless
# where Grafana is not installed: it says so and carries on.
run_step "sync chart notes" com.stockanalyzer.TradeJournalMain chartnotes sync
run_step "capture analysis" com.stockanalyzer.TradeJournalMain capture --month "$MONTH"
# Read the balance from the broker rather than carrying a number forward. It runs
# after the fills are in so the day's ledger has settled, and it is what makes the
# overview's account value a reading instead of an estimate.
run_step "record broker balance" com.stockanalyzer.TradeJournalMain trades balance \
    --date "$SESSION_DATE"
run_step "day P&L" com.stockanalyzer.TradeJournalMain pnl --period day --date "$SESSION_DATE"
# Bonds and commodities: the US Treasury 10- and 2-year yields (the Treasury's file), Brent and WTI (the open oil-prices
# dataset) and MCX crude oil, gold and silver (Groww's daily candles of their nearest futures), for the Bonds and
# Commodities page; and for the Institutional Investment page NSDL's FPI figures and NSE's participant-wise open interest
# file. Both are linked from CAN SLIM's header. A dozen or so small requests a night; the first run reads two years of
# NSDL months and a year of NSE's daily files, a few minutes. NSE's file comes out in the evening, after this batch has
# run: flows.sh (19:30 and 22:00) reads it the same evening, and this step then finds the day already held.
run_step "read bonds, commodities and institutional flows" com.stockanalyzer.CanSlimMain markets
# The Company Details page (what the company does, valuation, quarterly results, shareholding, filings and earnings
# calls) is not read here: its screener.in pages are read by a daily sweep (com.stockanalyzer.sweep, 09:00), a slow rotation over every
# stock, with ops/bin/screener-sweep.sh. The scan below still reads the company pages of the RS leaders for its own C and A scores.
# Without a screener.in session the query is skipped and the scan says so; holdings
# and the configured symbols are still scored (fundamentals from public company
# pages). Exit status 3 means a configured session was rejected: sign in again.
# --market also prices every listed NSE/BSE equity and ranks them together for RS. That is
# ~2,800 candle requests at the ingest rate limit (about 25 minutes), plus up to
# canslim.fundamentals.max.pages.per.run company pages at 12 s each for the RS leaders, so
# it runs last. Leaders whose page is not read tonight are picked up on later nights.
run_step "CAN SLIM scan" com.stockanalyzer.CanSlimMain scan --market
# Market Watch: the indices' members (NSE's lists; the SENSEX from the settings) and own bars with their RSI; for every
# stock whose bars do not reach back two years, the span before its first bar, once; then the market's breadth. After
# the scan, which has just read 400 days of every listed stock: the first run reads about 2,800 stocks (some 25
# minutes); later nights only the newly listed, and ten requests for the indices.
run_step "Market Watch: members, bars, breadth" com.stockanalyzer.CanSlimMain marketwatch
# Wedge Pop: Oliver Kell's pattern, read from the daily bars the two steps above have just stored, for every stock that
# trades enough. Only the database: no broker, no website, a minute or so.
run_step "Wedge Pop scan" com.stockanalyzer.WedgePopMain scan
# Stage 2: the stocks in the top 200 by MDT and MDT30 whose close is at or above the 10-day EMA over the 20 over the 50,
# and which have pulled back to an EMA, from the same bars. Only the database, a minute or so. --backfill 5 also reads
# the few sessions before tonight's that are not stored yet (a missed evening), for the pullback marks on the charts.
run_step "Stage 2 scan" com.stockanalyzer.Stage2Main scan --backfill 5
# Every account's active GTTs at Groww, read just before the stops below so the Watchlist page sets each new stop beside
# the GTT as it stands tonight. Reads only; ops/bin/gtts.sh reads them again every 15 minutes through the day.
run_step "read every account's GTTs" com.stockanalyzer.StopLossMain gtts
# The stops to sell the held shares at in the next session, every account's, each with what it rests on (an EMA, a trend
# line, a candle's low, the swing low, the cost of the shares): printed here, so this log keeps them, and sent as
# notifications, and kept for the Watchlist page with the GTT trigger and limit to set for each. Only the database, from
# the bars the CAN SLIM scan stored for today; a second run tells only a stop that has changed.
run_step "stop losses for the next session" com.stockanalyzer.StopLossMain suggest --date "$SESSION_DATE"

finish
