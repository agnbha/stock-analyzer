#!/usr/bin/env bash
# Every hour, all week. NSE's corporate announcements, for the Announcements page.
#
# Reads today's list again (filings come in all day, evenings and weekends too) and every day of the last
# nse.announcements.days (92) that has not been read since 06:00 the day after it, a request a day, one every three
# seconds: a run missed while the machine slept is made up by the next, and the first run reads the whole three months
# (about five minutes). A run stops after three failures in a row and leaves the rest for the next. No broker login is
# needed, and nothing else reads NSE's announcements, so it runs beside the other jobs.
# Output: logs/announcements/announcements-YYYY-MM-DD.log, and .err.log for the Java logging, unless run from a terminal.

source "$(dirname "${BASH_SOURCE[0]}")/common.sh"
use_dated_logs announcements

log "NSE announcements"
run_step "read NSE announcements" com.stockanalyzer.CanSlimMain announcements

finish
