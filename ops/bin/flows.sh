#!/usr/bin/env bash
# 19:30 and 22:00 IST, weekdays. The institutional flows, once NSE has published them.
#
# NSE puts a day's participant-wise open interest file up on its archive host that evening, well after the 15:35 evening
# batch has run (which reads it too, as part of `CanSlimMain markets`). On its own the batch reads each day's file the
# next afternoon, so the Institutional Investment page would be a trading day behind. This reads only the institutional
# series (a few small requests, no broker login), twice, to catch a late publication; most nights the second run finds
# nothing new. Idempotent, like every step. (NSE's provisional FII and DII cash-market figures are not read: NSE shows
# them only on its website, whose terms forbid automated collection.)
#
# NSDL's FPI figures for a trading day are reported the day after, so they still arrive with the next afternoon's batch.
# Its fortnightly report by sector is read here too: the listing and the newest report, two more requests, and a new
# report on the page the evening NSDL puts it up.

source "$(dirname "${BASH_SOURCE[0]}")/common.sh"

log "institutional flows"
run_step "read institutional flows" com.stockanalyzer.CanSlimMain markets --institutional

finish
