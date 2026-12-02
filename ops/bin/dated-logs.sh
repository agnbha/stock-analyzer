#!/usr/bin/env bash
# Dated logs, one folder per job. Sourced by common.sh, and by a script that has to log before it can source common.sh
# (that needs the jar). Never run directly.
#
# A job that uses this keeps its output apart from every other job's:
#   logs/<job>/<job>-YYYY-MM-DD.log       what it printed on standard output
#   logs/<job>/<job>-YYYY-MM-DD.err.log   what it printed on standard error
# launchd cannot put a date in a StandardOutPath, so the script opens the files itself. The plist's own path
# (logs/<job>/launchd.log) only catches what is printed before that, such as a missing jar.
#
# STOCK_ANALYZER_LOG_DIR moves the whole logs folder, for a test or a copy of the project.

_DATED_LOGS_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
LOG_DIR="${STOCK_ANALYZER_LOG_DIR:-$_DATED_LOGS_ROOT/logs}"

# use_dated_logs JOB [always]
# Sets LOG_FILE and ERR_FILE, then sends this script's standard output and error to them. Run from a terminal it leaves
# them on the screen, so a job started by hand shows what it is doing; "always" redirects even then (the market-day
# daemon, whose live view reprints every tick).
use_dated_logs() {
  local job="$1"
  JOB_LOG_DIR="$LOG_DIR/$job"
  mkdir -p "$JOB_LOG_DIR"
  LOG_FILE="$JOB_LOG_DIR/$job-$(date '+%F').log"
  ERR_FILE="${LOG_FILE%.log}.err.log"
  if [[ "${2:-}" == "always" || ! -t 1 ]]; then
    exec >>"$LOG_FILE" 2>>"$ERR_FILE"
  fi
}
