#!/usr/bin/env bash
# Every 15 minutes, 08:00 to 23:00. Every account's active GTTs from Groww, for the Watchlist page's stop-loss table,
# which sets each held stock's stop for the next session beside the account's own stop-loss GTT.
#
# Reads only (Groww's GTT list): nothing is set, changed or cancelled, which through Groww's API needs a registered
# static IP. A GTT set or changed in the Groww app shows on the page at the next run. Each account's reading is its
# login's cached token and about 14 small requests (the list takes a month of GTTs at a time, and a GTT lasts a year).
# Started outside the hours, it does nothing: the stops change only in the evening run, which reads the GTTs itself.
# Output: logs/gtts/gtts-YYYY-MM-DD.log, and .err.log for the Java logging, unless run from a terminal.

HOUR=$((10#$(date '+%H')))
if [[ -t 1 ]] || (( HOUR >= 8 && HOUR < 23 )); then
  :
else
  exit 0
fi

source "$(dirname "${BASH_SOURCE[0]}")/common.sh"
use_dated_logs gtts

log "GTTs"
run_step "read every account's GTTs" com.stockanalyzer.StopLossMain gtts

finish
