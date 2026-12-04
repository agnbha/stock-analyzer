#!/usr/bin/env bash
# Every 15 minutes, all week, and at 23:58. NSE's corporate announcements, for the Announcements page.
#
# Reads NSE's announcements feed (an RSS file NSE publishes for reading by machine, on its archive host) and keeps the
# listed companies' filings not held yet. The feed holds only the latest filings, so reads come often, and once more just
# before midnight in case it starts afresh each day. NSE's lists of listed companies, which give each filing its symbol,
# are read again twice a day. One small request a run, no broker login, so it runs beside the other jobs.
# Output: logs/announcements/announcements-YYYY-MM-DD.log, and .err.log for the Java logging, unless run from a terminal.

source "$(dirname "${BASH_SOURCE[0]}")/common.sh"
use_dated_logs announcements

log "NSE announcements"
run_step "read NSE announcements" com.stockanalyzer.CanSlimMain announcements

finish
