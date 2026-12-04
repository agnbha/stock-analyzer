#!/usr/bin/env bash
# Usage: ops/bin/company.sh details SYMBOL
#        ops/bin/company.sh summary SYMBOL [--call YYYY-MM] [--again]
#
# Reads one company from screener.in now, by hand. Company Details shows these commands, for the symbol picked, under
# its two Fetch buttons: paste one into Terminal on this Mac, then refresh the page.
#
#   details   the company's screener.in page: what it does, the fundamentals, the quarterly results, the shareholding,
#             the latest announcements and the list of concalls (CanSlimMain profiles --symbol). Not the concall summary,
#             so none of the summary allowance is used.
#   summary   screener.in's AI summary of the company's latest earnings call (CanSlimMain summary --symbol). The account
#             may open only ten summaries in thirty days, and reading summaries on the site uses the same ten; the
#             command says how many are used. A summary already held is not read again: --again reads it afresh, and
#             --call YYYY-MM reads another call the page lists.
#
# The credentials come from ~/.stock-analyzer.env, loaded as the scheduled jobs load it (the summary needs
# SCREENER_SESSION_ID). One page at a time, so it can run while the daily sweep is reading. Output on the screen; the
# exit status is the command's (3: the screener.in session was refused and needs renewing).

set -uo pipefail

usage() {
  echo "Usage: $0 details SYMBOL | summary SYMBOL [--call YYYY-MM] [--again]" >&2
  exit 2
}

[[ $# -ge 2 ]] || usage
WHAT="$1"
SYMBOL="$2"
shift 2
# NSE's symbols are letters, digits, & and - (M&M, BAJAJ-AUTO); anything else is a typing slip.
[[ "$SYMBOL" =~ ^[A-Za-z0-9][A-Za-z0-9\&_-]*$ ]] || usage
case "$WHAT" in
  details) [[ $# -eq 0 ]] || usage ;;
  summary) ;;
  *) usage ;;
esac

source "$(dirname "${BASH_SOURCE[0]}")/common.sh"

case "$WHAT" in
  details) exec java "${JAVA_FLAGS[@]}" -cp "$JAR" com.stockanalyzer.CanSlimMain profiles --symbol "$SYMBOL" ;;
  summary) exec java "${JAVA_FLAGS[@]}" -cp "$JAR" com.stockanalyzer.CanSlimMain summary --symbol "$SYMBOL" "$@" ;;
esac
