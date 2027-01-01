# Daily operating schedule

Eight scheduled jobs cover routine use. Everything is idempotent, so a missed run
costs nothing — the next one catches up.

All times are IST. If the machine is not on IST, either set its timezone or
shift the hours in the plists to match a 09:15–15:30 session.

| When | Job | What it runs | Why then |
|---|---|---|---|
| **08:58** Mon–Fri | `market-day.sh` | `MarketDayDaemon` | Starts before the open, makes sure the previous session is stored, and watches the day's purchases for their sell targets. From 09:16 it also checks the Watchlist's stocks for a gap at the open (a Mac notification for each; see the Watchlist in grafana/README.md). It follows the stocks any account holds (Groww's latest holdings reading with the fills since) and any stock traded during the day, not `symbols.txt`. Exits on its own after the close — this is a daily launch, not a service to keep alive. |
| **09:00** Mon–Fri | `screener-sweep.sh 600` | `CanSlimMain profiles --sweep --max-pages 600` | Alongside the daemon, two minutes after it starts. Reads 600 screener.in company pages for the Company Details, one every 20 seconds (about 3 h 20 min, so until about 12:20), in a rotation over every stock; no broker login, so it takes nothing from the daemon's request budget. Stops by 15:20 whatever happens, so it never runs into the evening batch. See *Filling in company details* below. |
| 09:15–15:30 | — | the daemon scans every 3 minutes, and every 10 seconds for a symbol you have traded today | Nothing manual. Poll → re-run the top-3 detector on the partial day → detect events → score → check purchases against their sell targets → redraw. Every symbol is scanned every 3 minutes (`monitor.poll.interval.seconds`); a symbol with a fill today, a buy or a sell, is scanned every 10 seconds (`monitor.active.poll.interval.seconds`) so a position is watched closely and its sell targets are announced within seconds. Every minute (`trades.live.import.interval.minutes`, 0 = off) it pulls the day's fills from the broker, so your buys and sells show on Candles and Calls while you trade, and a symbol moves to the faster scan within a minute of its first fill. The daemon logs how many traded symbols the day's request budget (`ingest.rate.limit.per.day`) has room for at that speed. |
| ~15:32 | — | the daemon reconciles, clears its staging, and exits | Re-fetches the authoritative tape, writes the canonical rows through the same path the nightly job uses, and drops the staged rows it superseded. After this the day is consolidated. |
| **15:35** Mon–Fri | `evening.sh` | ingest → log watchlist shortlist → evaluate → import fills → review fills (why each was taken, for Account Overview) → sync chart notes → capture → broker balance → day P&L → CAN SLIM scan → Market Watch → Wedge Pop → Stage 2 → every account's GTTs → stop losses for the held shares (printed to the log, notified, and kept for the Watchlist page) | Right after the close. The daemon has reconciled the session and exited by about 15:33 (the script waits for it if not), and the day's fills are all in the broker's order list, which serves only the current day. |
| **19:30, 22:00** Mon–Fri | `flows.sh` | `CanSlimMain markets --institutional` | NSE publishes the day's participant-wise open interest file on its archive host in the evening, after the 15:35 batch has read what was out. Without this the Institutional Investment page is a trading day behind. Reads only the institutional series: no broker login, a few small requests. NSE's provisional FII/DII cash figures are not read (only on NSE's website, whose terms forbid automated collection). |
| **22:30** Mon–Fri | `backup.sh` | `sqlite3 .backup` | A copy of the database after the day's last writes, as `data/backups/stock-analyzer-YYYY-MM-DD.db`: a consistent snapshot taken while the daemon or Grafana may be reading, made a single self-contained file and checked (`quick_check`) before it takes its name. The newest five are kept and older ones deleted; a copy that fails its check is thrown away and the older ones kept. Copies made by hand in `data/` are never touched. No jar or login. |
| **Every 15 minutes**, all week, and 23:58 | `announcements.sh` | `CanSlimMain announcements` | NSE's and BSE's corporate announcements for the Announcements page, from the RSS feeds the exchanges publish (nothing is read from NSE's website itself). NSE's holds only the latest filings, so it is read often and the page fills from the day it was set up; NSE's lists of listed companies (archive files) give each filing its symbol and are read again twice a day. BSE's holds the day's filings; Groww's instrument list turns its scrip codes into symbols, and a BSE copy of an NSE filing is listed once. Two small requests a run (BSE's compressed, about 100 KB); no broker login. A feed that cannot be read fails the run after the other is read. |
| **Every 15 minutes**, 08:00–23:00 | `gtts.sh` | `StopLossMain gtts` | Every account's active GTTs from Groww, for the Watchlist page's stop-loss table (each held stock's stop beside the account's own stop-loss GTT). Reads only: nothing is set, changed or cancelled, which through Groww's API needs a registered static IP. Uses each account's cached login; about 14 small requests an account, as the list gives a month of GTTs at a time. An account whose reading fails keeps its last good one on the page, marked. Does nothing outside the hours. |
| **Sat 10:00** | `weekly.sh` | hot-windows, 14-day gap backfill, 52-week ranges, week P&L | The prior has to be current before Monday's open, because the daemon's baseline entry signal reads it. |
| **1st, 10:00** | `monthly.sh` | month P&L, capture, reasons, statement export | The books for the month just closed. |

## Database backups

`ops/bin/backup.sh` (weekdays 22:30, `com.stockanalyzer.backup.plist`) keeps the newest five daily copies in
`data/backups/` (git-ignored, like all of `data/`). Run it by hand for a copy now; a second run the same day replaces
that day's. To go back to one: stop the market-day daemon (`launchctl kill TERM gui/$(id -u)/com.stockanalyzer.marketday`)
and Grafana, then copy it over `data/stock-analyzer.db` and delete `data/stock-analyzer.db-wal` and `-shm` (they belong to
the database being replaced); the next start puts the database back in WAL mode. Open a copy read-only to look into it
without restoring.

## Filling in company details

The evening batch does not read screener.in pages for the Company Details (it once did, a few a night). The sweep does,
every weekday from 09:00 (`com.stockanalyzer.sweep.plist`, which runs `ops/bin/screener-sweep.sh 600`) alongside the
market-day daemon. It needs no broker login, so it takes nothing from the daemon's request budget. Run the script by hand
to read more: `ops/bin/screener-sweep.sh [PAGES]` (default 100).

**What it reads.** The next PAGES companies in a rotation over every NSE stock the database holds, whatever their RS
rating: never-read companies first (those you have traded ahead of the rest), then the oldest copies. A company just read
goes to the back of the line, so none is asked about twice before all the others have been read once, however many runs
that takes; run it again and it carries on. (The CAN SLIM scan is a separate reader: it reads, for its own C and A scores,
the company pages of the stocks whose RS rating is 80 or more, up to 60 a night, most of them reused from earlier nights.)

**How many.** At 600 a weekday that is 3,000 a week, more than the 2,600-odd NSE stocks, so the rotation comes round once
a week and each copy is at most a week old once the first pass is done. The 600 take about 3 h 20 min, so a 09:00 start
ends around 12:20, well ahead of the 15:20 stop-by. With the scan's pages the day's total is about 600 to 660. Change the
count in the plist (and reload it) to read more or fewer.

**Pace.** screener.in answers a burst of about seven quick reads with HTTP 429 and then admits about one every ten seconds.
The sweep reads one page every 20 seconds (`SCREENER_SWEEP_INTERVAL_MS`, never below 12000), waits 60 seconds after a 429
and asks once more, and stops at a second one in a row; the company it was refused stays at the front of the line. A
hundred pages take about half an hour. `SCREENER_SWEEP_STOP_BY=15:20` (set in the plist) cuts the page count to what fits
before that time and makes a run that starts after it do nothing, so a late start (a machine that was asleep at 09:00)
never overlaps the 15:35 evening batch, whose scan reads company pages at its own, faster pace. Only one sweep runs at a
time. `ops/bin/company.sh details S` still reads one named company straight away (`CanSlimMain profiles --symbol S`,
with `~/.stock-analyzer.env` loaded as the jobs load it), and `ops/bin/company.sh summary S` its latest concall summary,
one of the ten screener.in allows in thirty days; Company Details shows both commands for the company picked.
Every script in `ops/bin` runs from the repo whatever folder it is typed in (`common.sh` changes to it first): the
database, the Groww token and the daemon's lock are paths under `data/` relative to the working folder, so a command run
from the home folder would otherwise fill a new, empty `~/data/stock-analyzer.db` that the dashboards never read.

## Why the evening order is what it is

It is dependency-driven, not arbitrary:

0. **`consolidate`** is normally a no-op — the daemon already did it at the
   close. It exists for the days the daemon did not run, and for a SIGKILL that
   skipped its shutdown.
1. **`daily`** writes `trading_day` and the top-3 windows.
1b. **`watchlist`** writes down the trend-score shortlist for the session just
   stored (the highest trend scores among complete sessions). It needs only step
   1, so it sits straight after it rather than behind the slow CAN SLIM scan.
   `v_watchlist_outcome` scores each shortlist against the session that follows
   it, so a night this step misses is a night missing from that record;
   re-running it later for the same date is harmless. No page shows it now: the
   Watchlist page lists the stocks ticked on Setups, CAN SLIM and Wedge Pop
   (grafana/README.md).
2. **`evaluate`** scores yesterday's predictions against the now-complete tape,
   so it needs step 1 to have finished.
3. **`trades import`** brings in fills, matches lots, and attributes reasons —
   reasons come from the events and alerts the daemon recorded during the day
   (events are recorded, but only the sell alert alerts).
   This step is why the evening job matters most: the broker's order list only
   serves the current day, so a session missed here cannot be fetched later.
4. **`capture`** compares step 3 against step 1. It has to be last, or it has
   nothing to compare against.
5. **`pnl`** prints the day.

If the daemon already reconciled at 15:32, steps 0 and 1 find nothing to do.
If it never ran, they are what save the day. Either way you end up with the same
rows, which is the point of routing both paths through one ingestion service.

**So is the evening job still needed?** Yes, for two reasons that have nothing
to do with candles. The daemon cannot cover a day it did not run, and steps 3 to
5 - importing fills, attributing reasons, capture, P&L - are journal work that
is independent of whether the market-hours process was up. Everything is
idempotent, so on a normal day the evening run simply skips the analysis steps
and does the bookkeeping.

One knock-on worth knowing: the live view's DAY% comes from the *previous*
session's stored close. Skip the evening job and tomorrow's monitor shows `-`
in that column until the next successful ingest.

## Install

```bash
mvn clean package

# Credentials live outside the repo so nothing secret can be committed.
cat > ~/.stock-analyzer.env <<'ENV'
GROWW_AUTH_MODE=totp            # or checksum
GROWW_TOTP_TOKEN=...            # totp mode: Groww's "TOTP token"
GROWW_TOTP_SECRET=...           # totp mode: Groww's "TOTP secret", the Base32 seed shown next to it
# GROWW_API_KEY=...             # checksum mode: Groww's "API key"
# GROWW_API_SECRET=...          # checksum mode: Groww's "API secret"
# SCREENER_SESSION_ID=...       # optional: screener.in 'sessionid' cookie, for CAN SLIM screening
DB_URL=jdbc:sqlite:/Users/you/projects/stock-analyzer/data/stock-analyzer.db
ENV
chmod 600 ~/.stock-analyzer.env
# To run a command by hand with the same settings the jobs use:
#   set -a; source ~/.stock-analyzer.env; set +a
#   java --enable-native-access=ALL-UNNAMED -cp target/stock-analyzer.jar com.stockanalyzer.DailyAnalysisMain ...
# These are the only place the Groww credentials live: application.properties carries none,
# and a test fails the build if a real value is put back there.

mkdir -p logs/market-day logs/evening logs/sweep logs/announcements logs/gtts logs/backup   # launchd does not create the folders its plists log into
cp ops/launchd/*.plist ~/Library/LaunchAgents/
for job in marketday evening flows sweep announcements gtts backup weekly monthly; do
  launchctl unload ~/Library/LaunchAgents/com.stockanalyzer.$job.plist 2>/dev/null
  launchctl load  ~/Library/LaunchAgents/com.stockanalyzer.$job.plist
done
launchctl list | grep stockanalyzer
```

The plists carry absolute paths, so regenerate or edit them if the repo moves.

### More than one Groww account

Each Groww login is a *profile*. Its fills, matched lots, open positions, P&L statements, balance and holdings are
kept apart from every other account's; the stock data (candles, sessions, windows, company details) is fetched once,
with the first account's login, and shared. The first account is the one in `~/.stock-analyzer.env`. Name it there,
and list the env files of the others:

```bash
# in ~/.stock-analyzer.env
GROWW_PROFILE_NAME=main                          # the first account's name; "main" if left out
GROWW_PROFILE_FILES=~/.stock-analyzer-second.env # further accounts, comma-separated

# ~/.stock-analyzer-second.env, one per further account (chmod 600)
GROWW_PROFILE_NAME=second
GROWW_AUTH_MODE=totp
GROWW_TOTP_TOKEN=...
GROWW_TOTP_SECRET=...
```

The other files are read by the application, not sourced by the scripts, so keep `ops/bin/common.sh` loading
`~/.stock-analyzer.env`. Each login caches its own token beside `data/.groww-token.json`
(`data/.groww-token-second.json`).

- The market-day daemon imports every account's fills each minute, follows a symbol any account trades every 10 s,
  and works out sell targets per account; another account's alerts name it ("Sell target +1% (second)").
- The evening, weekly and monthly jobs read the broker and write statements for every account. A command takes
  `--profile NAME` to act on one; `trades add`, `trades note`, `trades import --csv` and `trades balance --cash`
  act on the first unless told otherwise. The monthly statement of another account is written beside the first's,
  with its name added (`statements/2026-10-second.csv`).
- `TradeJournalMain profiles` lists the accounts and what each holds. The journal from before profiles belonged to
  no account; the first start gives it to the first account. A renamed account keeps its rows only if they are moved:
  `TradeJournalMain profiles rename --from old --to new`, then change `GROWW_PROFILE_NAME`.
- The account pages (Account Overview, Candles and Calls) have an **Account** box. They open on the
  first account; tick more than one to add them up.

Do not change which file is first once there is a journal: the first account is the one the old rows went to, and
its login fetches the stock data.

## Running a job by hand

Every script takes the same arguments as the underlying command and is safe to
re-run:

```bash
ops/bin/evening.sh                 # today
ops/bin/evening.sh 2026-08-27      # a specific session
ops/bin/weekly.sh
ops/bin/market-day.sh --dry-run    # alerts to console only
```

## When something fails

- **A step fails, the batch continues.** A broken trade import must not cost you
  the night's analysis. The script logs which steps failed and exits non-zero.
- **Some symbols fail during ingest → nothing to do.** The planner works out
  what is missing by set difference, so a symbol that failed tonight is simply
  still missing tomorrow and gets picked up then.
- **Every symbol fails → the job exits non-zero.** That is not a quiet market
  day; it means credentials, connectivity or an API entitlement is broken, and
  it is deliberately loud so a scheduled run cannot fail silently.
- **Check the daemon is alive:** `java --enable-native-access=ALL-UNNAMED -cp target/stock-analyzer.jar
  com.stockanalyzer.MarketDayDaemon status` prints the last heartbeat and warns
  when it is more than ten minutes old.
- **Where the logs are.** The market-day daemon, the evening batch and the sweep each keep a folder of
  dated logs, a pair a day, so one job's output never lands in another's:

  | Job | Folder | Files |
  |---|---|---|
  | market-day daemon | `logs/market-day/` | `market-day-YYYY-MM-DD.log` is the live view, reprinted each tick; `market-day-YYYY-MM-DD.err.log` is the record of what happened — sell alerts fired, events detected, failures |
  | evening batch | `logs/evening/` | `evening-YYYY-MM-DD.log` has the steps and their reports; `evening-YYYY-MM-DD.err.log` the Java logging |
  | sweep | `logs/sweep/` | `sweep-YYYY-MM-DD.log` and `sweep-YYYY-MM-DD.err.log`, the same way |
  | announcements | `logs/announcements/` | `announcements-YYYY-MM-DD.log` (each run adds to the day's) and its `.err.log` |
  | GTTs | `logs/gtts/` | `gtts-YYYY-MM-DD.log` (each run adds to the day's: how many GTTs each account has) and its `.err.log` |
  | backup | `logs/backup/` | `backup-YYYY-MM-DD.log`: the copy made, its size, and any older copy deleted |

  Each script opens its own pair (`ops/bin/dated-logs.sh`) because launchd cannot put a date in a path, and run by hand
  from a terminal the evening batch and the sweep print to the screen instead. A run on the same day adds to that day's
  files. The `launchd.log` in each folder only ever holds bootstrap errors from before the redirect, such as a missing
  jar; launchd does not create its folder, so `mkdir -p logs/market-day logs/evening logs/sweep logs/announcements logs/gtts logs/backup` before loading the
  plists. The flows, weekly and monthly jobs still write `logs/<job>.out.log`, which launchd keeps appending to.
- Starting the daemon by hand with your own redirect puts everything in
  whichever file you named, not the dated ones. Prefer `ops/bin/market-day.sh`,
  which is also what launchd runs.

## CAN SLIM, the whole market, and the screener.in session

The nightly scan covers every listed NSE and BSE equity: `evening.sh` runs
`CanSlimMain scan --market` (the library default, `canslim.market.enabled`, stays false so a
hand-run `scan` is still quick). That is about 2,800 daily-candle requests through
the rate limiter, 20-45 minutes the first time, so run it in the evening and not during market
hours; start with `scan --market --limit 50` to see it work. Only companies above ₹1,000 Cr of market
cap are selected, and that figure is read from each company's screener.in page, so the selected list
grows over the first nights as the page budget allows. The list of symbols is
`data/instruments.csv`, downloaded from Groww and refreshed daily.

The list names symbols that Groww's candle API will not serve (HTTP 400 `GA001`, or no bars at all). A
scan remembers each one in the `market_reject` table and does not ask about it again for
`canslim.market.reject.days` (30; 0 turns the memory off), then tries it once more and forgets it if it is
served. The report says how many were skipped and how many are new; `SELECT * FROM market_reject` lists
them. Outages, rate limits and token failures are never remembered, nor are holdings or configured symbols
skipped, and a scan that is refused far more listings than dead symbols could explain remembers none.
`canslim.market.exclude` is the manual, permanent version: a symbol named there is never asked about.

`evening.sh` ends with that CAN SLIM scan. Its fundamental
filter runs on screener.in, which needs a signed-in session: sign in at
https://www.screener.in in a browser (Google sign-in is fine), open the
developer tools' cookie list for `www.screener.in`, and put the `sessionid`
value in `~/.stock-analyzer.env` as `SCREENER_SESSION_ID`.

- Without it, the step still runs: the query is skipped and the report says so,
  and holdings and the configured symbols are scored from screener.in's public
  company pages (re-read only when a company may have reported a new quarter),
  for buy and sell signals alike. Only
  candidates outside those symbols are missed.
- When a configured session expires the step finishes its scan and stores the
  results, then fails with exit status 3 and a message saying so. Sign in again
  and replace the value; nothing else needs changing.
- The scan prices one year of daily bars per symbol (one request each), so a
  scan of ~200 symbols takes a couple of minutes. Company pages are read 12 seconds
  apart - screener.in answers anything faster with HTTP 429 - and at most 60 per
  scan (`canslim.fundamentals.max.pages.per.run`), so a first scan with many to read
  fills the cache over several nights, holdings and the universe first and then the
  market's leaders, strongest RS first. After that, pages are read again only in
  reporting season (mid-Jan, Apr, Jul and Oct to mid-Feb, May, Aug and Nov), for the
  companies yet to show the new quarter. Like a backfill, keep it out of market hours.

## Do not run a backfill during market hours

The rate limiter is shared *within* a process, not across processes. The daemon
and a second JVM running `backfill` each get their own token bucket, so together
they can exceed the provider's ceilings and get everything throttled — including
the live monitor. They would also contend for the SQLite write lock.

A 429 now pauses every worker in that process for as long as the server's
`Retry-After` says, so one throttled request no longer leaves the other four
threads hammering. That helps within a process; it does nothing across two.

Run backfills in the evening, or on a weekend. The Saturday job already covers a
rolling 14-day window for anything that slipped through.

## One-off jobs, not scheduled

```bash
# Seed history the first time
java --enable-native-access=ALL-UNNAMED -cp target/stock-analyzer.jar com.stockanalyzer.DailyAnalysisMain \
     backfill --from 2026-01-01 --to 2026-08-30

# Give the trend-score shortlist's scorecard a record from its first day: rebuild the shortlists the stored sessions
# would have produced. Evenings that evening.sh logged are kept; nothing is fetched from the API.
java --enable-native-access=ALL-UNNAMED -cp target/stock-analyzer.jar com.stockanalyzer.DailyAnalysisMain \
     watchlist-replay --from 2026-06-01

# After changing the detector rules - writes a parallel, comparable series
java --enable-native-access=ALL-UNNAMED -cp target/stock-analyzer.jar com.stockanalyzer.DailyAnalysisMain \
     recompute --from 2026-01-01
# A changed minimum gain, or minimum hold (intraday.min.hold.minutes), is a changed detector. The series is
# rebuilt from the stored candles with no API calls. The dashboards offer every version and default to the
# newest, so until this has run the windows on the charts are empty; run hot-windows afterwards so the
# time-of-day prior reads the new series too.

# Read one company's screener.in page for the company details on Candles and Calls, now, whatever the age
# of its copy. The evening batch no longer reads these pages; ops/bin/screener-sweep.sh reads them in bulk, a
# rotation over every stock, 20 s apart. Slow by design: pages are 12 s apart here.
java --enable-native-access=ALL-UNNAMED -cp target/stock-analyzer.jar com.stockanalyzer.CanSlimMain \
     profiles --symbol RELIANCE

# Market Watch: read the indices' members now; for every stock whose bars do not reach back marketwatch.history.days,
# the span before its first bar (once); the indices' own bars and RSI; and work out the market's breadth (evening.sh does
# this after the CAN SLIM scan; the first run is some 25 minutes). --no-bars reads the members and works out the
# breadth from the bars held, reading nothing from the broker.
# Not during market hours: the bars go through the broker's rate limits, which the daemon is using.
java --enable-native-access=ALL-UNNAMED -cp target/stock-analyzer.jar com.stockanalyzer.CanSlimMain marketwatch

# After changing the charge schedule
java --enable-native-access=ALL-UNNAMED -cp target/stock-analyzer.jar com.stockanalyzer.TradeJournalMain pnl --rebuild

# Read the balance from the broker. evening.sh does this nightly; run it by hand
# to refresh the account value mid-day, or after depositing or withdrawing funds.
java --enable-native-access=ALL-UNNAMED -cp target/stock-analyzer.jar com.stockanalyzer.TradeJournalMain trades balance

# Only when the API cannot be reached - stored as 'manual', and the dashboards say so
java --enable-native-access=ALL-UNNAMED -cp target/stock-analyzer.jar com.stockanalyzer.TradeJournalMain \
     trades balance --cash 250000 --invested 50000
```

**Every December:** add next year's NSE holidays as a new file,
`src/main/resources/nse-holidays-<year>.txt`, from NSE's trading-holidays circular on
nsearchives (2027's: NSE/CMTR/78111); append it to `alerts.holidays.file` (a
comma-separated list, read together) and rebuild. The calendar warns at startup when its last
date is under 30 days away. History self-corrects — a day with no data for any
symbol is recorded as non-trading — but the calendar looks forward and cannot.
