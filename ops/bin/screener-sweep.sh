#!/usr/bin/env bash
# Usage: ops/bin/screener-sweep.sh [PAGES]        (default 100)
#
# Fills in the company details (the Company Details page and the Candles and Calls panel). com.stockanalyzer.sweep.plist
# runs it every weekday at 09:00, alongside the market-day daemon (it needs no broker login, so it takes nothing from the
# daemon's request budget); run it by hand to read more. It reads the next PAGES screener.in company pages in a
# rotation over every stock the database holds: never-read companies first (the ones you have traded ahead of the rest),
# then the oldest copies. A company just read goes to the back of the line, so none is asked about a second time until
# every other one has had its turn, however many runs that takes. Run it again and it carries on where it stopped.
#
# Pacing is what screener.in measured out to be safe: it answers a burst of about seven quick reads with HTTP 429 and then
# admits roughly one every ten seconds. This reads one page every 20 seconds, twice that, one page at a time; on a 429 it
# waits 60 seconds and asks once more, and a second 429 in a row ends the run (the company it refused stays at the front
# of the line). A hundred pages take about half an hour. The nightly jobs keep their own, faster 12 s pace.
#
# SCREENER_SWEEP_INTERVAL_MS changes the gap, never below 12000 (the 12 s the nightly jobs already use).
# SCREENER_SWEEP_STOP_BY=HH:MM (local time) keeps it from reading past that time: the page count is cut to what fits
# before it at this pace, and a run that starts after it reads nothing. The daily job sets 15:20, because the 15:35
# evening batch reads company pages too (the CAN SLIM scan's), and two readers together go faster than screener.in admits.
# Only one sweep runs at a time. No broker login is needed.
# Output: logs/sweep/sweep-YYYY-MM-DD.log (what it did) and .err.log (the Java logging), unless run from a terminal.

PAGES="${1:-100}"
if ! [[ "$PAGES" =~ ^[1-9][0-9]*$ ]]; then
  echo "Usage: $0 [PAGES]   (PAGES is a whole number of at least 1, default 100)" >&2
  exit 2
fi

INTERVAL_MS="${SCREENER_SWEEP_INTERVAL_MS:-20000}"
if ! [[ "$INTERVAL_MS" =~ ^[0-9]+$ ]] || (( INTERVAL_MS < 12000 )); then
  echo "SCREENER_SWEEP_INTERVAL_MS must be a number of milliseconds, at least 12000 (got '$INTERVAL_MS')" >&2
  exit 2
fi

STOP_BY="${SCREENER_SWEEP_STOP_BY:-}"
STOP_NOTE=""
if [[ -n "$STOP_BY" ]]; then
  if ! [[ "$STOP_BY" =~ ^([01][0-9]|2[0-3]):[0-5][0-9]$ ]]; then
    echo "SCREENER_SWEEP_STOP_BY must be a time of day as HH:MM, 00:00 to 23:59 (got '$STOP_BY')" >&2
    exit 2
  fi
fi

# From here on the output goes to logs/sweep/sweep-YYYY-MM-DD.log and .err.log (to the screen when run from a terminal).
# The arguments were checked above, so a mistake there still shows on the screen.
source "$(dirname "${BASH_SOURCE[0]}")/dated-logs.sh"
use_dated_logs sweep

if [[ -n "$STOP_BY" ]]; then
  stop_epoch="$(date -j -f '%Y-%m-%d %H:%M:%S' "$(date +%F) $STOP_BY:00" +%s)"
  fits=$(( (stop_epoch - $(date +%s)) * 1000 / INTERVAL_MS ))
  if (( fits < 1 )); then
    echo "$(date '+%F %T') It is past SCREENER_SWEEP_STOP_BY ($STOP_BY): nothing to read."
    exit 0
  fi
  if (( PAGES > fits )); then
    STOP_NOTE=" (cut from $PAGES to end by $STOP_BY)"
    PAGES=$fits
  fi
fi

source "$(dirname "${BASH_SOURCE[0]}")/common.sh"

# One sweep at a time: two together would read twice as fast as screener.in allows, and the same pages twice.
LOCK_DIR="$REPO_ROOT/data/.screener-sweep.lock"
mkdir -p "$REPO_ROOT/data"
if ! mkdir "$LOCK_DIR" 2>/dev/null; then
  holder="$(cat "$LOCK_DIR/pid" 2>/dev/null || true)"
  if [[ -n "$holder" ]] && kill -0 "$holder" 2>/dev/null; then
    echo "A sweep is already running (pid $holder). Not starting a second." >&2
    exit 1
  fi
  log "clearing the lock left by a sweep that is no longer running"
  rm -rf "$LOCK_DIR"
  mkdir "$LOCK_DIR"
fi
echo $$ > "$LOCK_DIR/pid"
trap 'rm -rf "$LOCK_DIR"' EXIT

# The Java client does the pacing (and the 429 handling); the config reads this variable ahead of application.properties.
export CANSLIM_SCREENER_REQUEST_INTERVAL_MS="$INTERVAL_MS"

log "screener.in sweep: $PAGES pages${STOP_NOTE}, one every $((INTERVAL_MS / 1000)) s, about $(( (PAGES * INTERVAL_MS / 1000 + 59) / 60 )) minutes"
run_step "company profile sweep" com.stockanalyzer.CanSlimMain profiles --sweep --max-pages "$PAGES"

finish
