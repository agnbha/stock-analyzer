# Dashboards

Three tabs over the same SQLite file the analyzer writes. No exporter, no API,
no second copy of the data — Grafana reads `data/stock-analyzer.db` directly
through the [SQLite datasource plugin](https://grafana.com/grafana/plugins/frser-sqlite-datasource/).

## Run it

**Without Docker** (nothing installed system-wide):

```bash
./grafana/run-local.sh      # http://localhost:3000, admin/admin
```

Downloads the standalone Grafana build into `grafana/.runtime/` the first time
(about 100 MB), installs the SQLite plugin there, rewrites the datasource path
to point at this repo's database, and starts it. Delete `grafana/.runtime/` to
undo everything. Ctrl-C stops it.

**With Docker**, if you have it:

```bash
cd grafana && docker compose up -d
```

Either way you get the plugin, the datasource and all three dashboards in a
"Stock Analyzer" folder. Under Docker the database is mounted read-only, so a
dashboard can never modify the journal; running locally, open it read-only if
the daemon is live.

## Sharing it with someone else

Grafana listens on this Mac only (`http_addr = 127.0.0.1` in the `custom.ini` that `run-local.sh` writes), so nothing else
on the network can reach its login page. The dashboards read the whole trading database, so do not publish the port; put
[Tailscale](https://tailscale.com) in front of it. Tailscale makes a private network (a *tailnet*) of the devices you sign in,
reachable from any city, and can share one device with another person's account without giving them the rest.

1. Install Tailscale on this Mac (the Mac App Store, or tailscale.com/download/mac) and sign in. macOS asks to allow its
   network extension.
2. In the admin console, DNS page: turn on MagicDNS and HTTPS certificates.
3. Publish Grafana to the tailnet over HTTPS, forwarding to the local port:
   `/Applications/Tailscale.app/Contents/MacOS/Tailscale serve --bg 3000`. It prints the address,
   `https://<this-mac>.<tailnet>.ts.net`.
4. In the admin console, Machines, this Mac's menu, Share: send the invite link to the other person. They install Tailscale,
   sign in with their own account, accept the link, and open that address. They see only this Mac.
5. Limit what a shared person can reach to the HTTPS port. In the policy file (Access controls), for example:

   ```json
   "grants": [
     {"src": ["autogroup:shared"], "dst": ["<this Mac's host alias or tag>"], "ip": ["tcp:443"]}
   ]
   ```

   (An example: check the syntax against Tailscale's current grants documentation and use the policy editor's preview.)

Tailscale only decides who can reach the page; who can sign in to Grafana is still its own list of users (Administration,
Users). Give anyone you share with a **Viewer** account: they open every dashboard and cannot edit or save. A Viewer can
still send their own queries to the data source, so they can read the whole database, trades included.

The Mac has to stay awake, online and signed in to Tailscale. `tailscale serve status` shows what is published and
`tailscale serve reset` takes it down. To reach Grafana from other devices on the home network instead, start it with
`GF_SERVER_HTTP_ADDR=0.0.0.0`. The Docker setup (`docker-compose.yml`) still publishes port 3000 on every interface.

## Notes on the charts: documenting a call

Notes on a chart are Grafana annotations. To write one:

1. **Click** a point on a candle chart. The tooltip pins and shows an **Add annotation** button.
2. Press it, write the note - why you are in or out, what you expect, the plan - and add two **tags**:
   - the **symbol**, in capitals, spelled as in the symbol picker (`RELIANCE`, `M&M`, `BAJAJ-AUTO`), and
   - a **sentiment**: `BULLISH`, `BEARISH` or `NEUTRAL`. (`BUY` or `SELL` too, if you like; other words such as
     `NERVOUS` are kept but are not read as a market view.)
3. **Save.** The note appears at once as a cyan dashed line; hover its marker to read it, and use the pencil and bin
   in the hover box to edit or delete it.

The symbol tag is what makes a note show: it is drawn on every chart of that symbol - Candles and Calls, Stock
Trend and CAN SLIM - wherever you wrote it, and on Account Overview (which has no symbol
picker) when it is tagged `BUY` or `SELL`. A note without the symbol tag is saved but not drawn, which keeps another
symbol's notes off the candles; tags are matched exactly, so `reliance` will not show.

**Your notes are kept in the analyzer's database too.** Grafana stores them in its own file, so they were not in the
journal, and would be lost with Grafana's volume. `chartnotes sync` copies them into the `chart_note` table
(`evening.sh` runs it each night; run it by hand to see a note straight away). The table on **Candles and Calls**
(*notes written on the charts*) lists every note for the symbol, newest first, plus any with no symbol tag, so a note
can be found even when it is not drawn. A note edited in Grafana is updated on the next sync, and one deleted there is
marked as deleted, not lost.

**Generic sentiments.** A note is counted under the first tag that is `BULLISH`, `BEARISH` or `NEUTRAL`, and the
home-made labels that stand for them count as the same: `UP`, `UPTREND` and `LONG` are `BULLISH`; `DOWN`, `DOWNTREND`
and `SHORT` are `BEARISH`; `LEVEL`, `FLAT`, `SIDEWAYS` and `RANGE` are `NEUTRAL`. The mapping is `notes.sentiment.aliases`.
Grafana's own tags are never rewritten: a note tagged `UP` stays `UP` there and is stored as `BULLISH` here.

**A note with no symbol tag** (one written before the symbol tag was needed) is not drawn, and cannot be edited from the
chart. List them with `chartnotes list`, and give each a symbol with `chartnotes assign --id 3 --symbol RELIANCE`: it is
then drawn on that symbol's charts, from the analyzer's copy, and on Account Overview whatever its
tags. To keep a symbol's notes to some dashboards,
`chartnotes draw --symbol RELIANCE --on candles,canslim` (the names are the dashboards' uids without `stockanalyzer-`);
`--on all` draws them everywhere again. This governs only the notes given a symbol by hand: one tagged with its symbol
is drawn by Grafana itself, wherever its tag matches.

To record *why* a call was made against the fills themselves, use `trades note` (see the main README). The call is
drawn on the candle charts for you, as a light-blue (buy) or orange (sell) dashed marker with the sentiment and your
note on hover; the same words appear on the **every call** table.
Those markers come from the journal, so the pencil and bin in their hover box do nothing: run `trades note` again to
change one.

**Why the built-in annotation layer is the notes layer, and invisible as a switch.** Grafana offers *Add annotation*
only while a dashboard's built-in "Annotations & Alerts" layer is enabled, and only that layer redraws the moment you
save. So each dashboard keeps it enabled, hides its switch, and gives it a tag filter (the symbol) instead of "every
note made on this dashboard". Do not switch it off to tidy the chart: you could no longer annotate.

## Troubleshooting

**`Grafana-server Init Failed: Could not find config defaults, make sure
homepath command line parameter is set or working directory is homepath`**

The `grafana cli` command shares the server's startup path, so it needs
`--homepath` too — not just `grafana server`. Every invocation wants it:

```bash
RUNTIME=grafana/.runtime
HOME_PATH=$RUNTIME/grafana-v11.6.0
$HOME_PATH/bin/grafana cli --homepath "$HOME_PATH" \
    --pluginsDir "$RUNTIME/plugins" plugins install frser-sqlite-datasource
```

`run-local.sh` passes it. If you hit this after a failed first run, the script
had aborted before writing `custom.ini`, leaving a half-built runtime — delete
`grafana/.runtime/` and run it again.

**Port 3000 already in use:** `lsof -ti:3000 | xargs kill`, or set
`GF_SERVER_HTTP_PORT`.

**Panels say "no data":** check the datasource first —
Connections → Data sources → StockAnalyzer → Save & test should say *Data source
is working*. If it does, the tables are simply empty; see below.

## The dashboards need data before they show anything

They are views over the tables, so an empty table is an empty panel — not a bug.
What each tab needs:

| Tab | Needs | Command |
|---|---|---|
| Candles and Calls | sessions (weeks of them, for the weekly panel) | `DailyAnalysisMain backfill --from ... --to ...` |
| Candles and Calls, markers | trades | `TradeJournalMain trades import` or `trades add` |
| Account Overview | trades, why each was taken, and a balance for a true account value | `trades import`, `trades review`, `trades balance --cash ...` |
| CAN SLIM | a scan | `CanSlimMain scan` (or the nightly `evening.sh`) |
| Wedge Pop | the daily bars, then a scan of them | `CanSlimMain scan --market`, then `WedgePopMain scan` (or `evening.sh`) |
| Setups | the scans: CAN SLIM's for the RS ratings, Wedge Pop's for the EMAs, Stage 2's | `CanSlimMain scan --market`, then `WedgePopMain scan` and `Stage2Main scan` (or `evening.sh`) |
| Stage 2 | the daily bars, then the Stage 2 scan of them | `CanSlimMain scan --market`, then `Stage2Main scan` (or `evening.sh`) |
| Bonds and Commodities | the yields and prices; Groww's login for the MCX ones | `CanSlimMain markets` (or the nightly `evening.sh`) |
| Institutional Investment | the FPI, FII and DII flows and positions | `CanSlimMain markets` (or `evening.sh`) |
| Market Watch | the indices' members and own bars, every stock's bars two years back, the breadth | `CanSlimMain marketwatch` (or `evening.sh`) |
| Liquidity and Float | the daily bars; the companies' screener.in pages for the shareholding | `CanSlimMain scan --market` (or `evening.sh`), `ops/bin/screener-sweep.sh` |
| Company Details | the companies' screener.in pages | `ops/bin/screener-sweep.sh`, `ops/bin/company.sh details S` |
| Announcements | the older of NSE's and BSE's announcements feeds' last reads | `CanSlimMain announcements` (every 15 minutes, `ops/bin/announcements.sh`) |

With a single session ingested and no trades, expect one candle in the daily
panel, one bar in the weekly panel, and two empty tabs.

The weekly panel draws each week from the minute-derived sessions where the database has them, and from the daily
candles (`daily_bar`, the whole market's, kept by the nightly ingest) for the sessions it does not. A symbol added to
the tracked list has minute history for only about three months, and one outside the list has none, but both still
show six months of weeks. A day held both ways is counted once, as the session, and the two agree to a few paise.

## Moving between pages

The header of every page holds the same four menus, in this order:

| Menu | Pages |
|---|---|
| **Market** | Market Watch, Institutional Investment, Bonds and Commodities, Announcements, Liquidity and Float |
| **Setups** | Setups, CAN SLIM, Wedge Pop |
| **Analysis** | Stock Trend, Company Details |
| **Actions** | Watchlist, Candles and Calls |

Grafana fills each menu from the pages tagged for it (`nav-market`, `nav-setups`, `nav-analysis`, `nav-actions`), lists
them alphabetically, and leaves out the page you are on. A menu carries the page's choices along: the stock picked stays
picked on the page opened (where that page has a Symbol box), and so do the sector, the account and the chart's
choices where the page has the same box. The time range does not go: each page opens on its own default range, since a
trading day on Candles and Calls and months on the scans mean different things. The stock's own pages are also a row
of buttons in each page: under the chart on Candles and Calls, Stock Trend, CAN SLIM, Wedge Pop, Setups and the
Watchlist; at the end of the Quarterly results section on Company Details; and between the chart and the list on
Announcements. Account
Overview and Help are in no menu; Grafana's own dashboard list opens them.

## The three tabs

**Account** (top of Account Overview and Candles and Calls) — whose buys, sells, P&L, balance and
holdings to show, when there is more than one Groww account (see
[ops/README.md](../ops/README.md#more-than-one-groww-account)). A page opens on the first account; tick more than one
to add them together: the tiles sum each account at its own latest reading, the per-day charts add the accounts day
by day, and the tables gain an Account column. Prices, candles and windows are the same whichever is picked.

**Symbol** (Candles and Calls, Stock Trend, CAN SLIM, Company Details, Announcements, Wedge Pop and Setups) — type part of the symbol or
of the company's name: each choice reads the symbol and the name (`RELIANCE · Reliance Industries`) and picks the
symbol. The names are Groww's, from its instrument list, which the nightly CAN SLIM scan stores for every listed stock
it reads (`instrument.name`); a stock it has not named yet shows the name NSE's list of listed companies gives it, and
one that neither names shows its symbol alone.

**Account Overview** — money in the account, total staked, gains and losses, and
what it all cost. Stat tiles across the top, then the account value over time,
per-day gains/losses and bet amounts side by side, then:

- **Realized gains and losses by month**: a bar chart of each month's gross and net P&L on the lots closed in it,
  and beside it a table of each month's lots closed, won and lost, win rate, gross, charges, net and return.
- **Bought and sold in the time range**: every order (its fills added up, at their average price), newest first,
  with **Why** it was taken, worked out each evening by `trades review` (step 3b of `ops/bin/evening.sh`) from what
  was known before the fill. A buy is read against the scans' last runs before it: **in CAN SLIM's or Wedge Pop's
  buy range** (up to 5% over the pivot), a **pullback** (Wedge Pop's, or to a Stage 2 EMA: within 1% over it or
  under), **near a pivot** (up to 5% under it), **Stage 2, near EMA 10** (within 3%), **extended** (further over) or
  **no setup**; the best of them is the reason and the others follow in **Details**. A sell is read against the 10-,
  20- and 50-day EMAs of the session before (**at** or **under EMA 10/20/50**: within 1% over it or under) and the
  stop suggested for its session (**at the suggested stop**); else it was **your own stop** (under the cost) or
  **profit taken** (over it). Intraday (MIS) orders are marked so. **vs level %** is the price against that pivot,
  EMA, stop or cost; **Realized P&L** and **Return %** are a sell's gross on the lots it closed. CAN SLIM's runs go
  back to late October and Wedge Pop's to early December, so an older buy reads only Stage 2 (whose runs go back a
  year). The thresholds are `review.*` in application.properties.
- **What the account holds now: add to it today?**: the shares held now at the price now, as on the Watchlist, with
  **Yes** when the stock is at a buy point (in a buy range, a Wedge Pop pullback, or in Stage 2 back at its 10-day
  EMA), **Wait** when one is near (up to 5% under a pivot, or within 3% over the 10-day EMA in Stage 2) and **No**
  otherwise: under your cost (adding would average down), a sell signal, under the 50-day EMA, extended or no setup.
- The **Trades** box at the top picks every trade, delivery (CNC) only or intraday (MIS) only, for the trades and the
  months; taxes and charges stacked are last.

The account value line is worth understanding before trusting it: *recorded
cash* is whatever you last told the journal (`trades balance --cash`), *cumulative
net P&L* is derived from closed lots, and *account value* adds them. If you have
never recorded a balance, the line is P&L alone — a different claim from "this is
what the account is worth", which is why all three are plotted rather than one.

**Candles and Calls** — pick a symbol, one of the stocks held now by the accounts picked under **Account** (Groww's
latest holdings reading with the buys and sells since; the configured `symbols.txt` list is no longer offered); daily
candles on top, weekly below, both
marked with the buys (blue) and sells (orange) you actually took, plotted at the
average fill price for that session or week. Underneath, every call with its
reason attached.

The page opens with one row of figures, written as Groww writes them. It follows the **Session** box (every session in
the time range unless you pick some), and the page refreshes every minute.

- **Share price** ₹1,311.50, **Difference from close** -1.90 (0.14%) (red for a fall, green for a rise) and **Range**
  1D · 6 Nov, large on the left. The price is the close of the newest minute in the sessions picked: during market
  hours the minute still forming, which moves with every poll of the live monitor. The difference runs from the close
  before the first session picked to that price. **Range** counts the market days covered and names them (5D · 2
  Nov → 6 Nov): 1D for one session, 5D for a week, as Groww's 1W or 1M. The default, every session in the time range,
  shows the move across the range; a session in between that is not picked does not change it.
- **Difference from bought**, beside the share price: what the shares of the stock you still hold are worth at the share
  price. Of the buys in the newest session picked (today, by default), what has not been sold since: the journal's
  lots say how much of each buy has gone, the earliest buys first, so a buy half sold counts what is left, at its own
  price, and one sold out counts for nothing. Each unsold share counts how far the price is from what was paid, added
  up: +1,250.00 (0.50%) is the gain in rupees, then as a percent of the money laid out. It is before charges, and it is
  0.00 when nothing is unsold (you bought none, or sold it all). Pick an older session and it is that session's
  purchases at that session's last price.
- **Today's gain/loss**, next to it: what the symbol on the page has **made today**, losses taken off gains. It is the
  gain on every share of it sold so far today, **before charges** (the lots its sells closed), so the tiles of the
  stocks you traded add up to the day's gross P&L on the Account Overview. It moves when a sell is imported (every
  minute while the market is open), is 0.00 before the stock's first sale today, and is today's whatever sessions the
  page shows (it starts again at 0.00 the next day). It shows even for a symbol with no minute data.
- On the right, in two rows of tiles: the **Previous close** the difference is measured from, the **Open** of the first session picked, the
  **High**, **Low** and **Volume** across the sessions picked, how far the price sits above or below their VWAP (for
  one session, the purple line), and **As of**, when the newest price was read, to the second (6 Nov 14:45:18).

With no close before the first session (it is the first one stored for the symbol, or the session before is missing
for it), the difference is measured from the first session's open and the tile says *(open)*.

Amounts use Indian grouping (₹1,23,456.78; volume 1,55,57,042). The previous close is the last trade of the session
before, the level of the chart's dotted *Previous close* line. NSE's official closing price is an average of the last
30 minutes, so Groww's difference can differ by a few paise. If that session is missing for the symbol, there is no
difference from an older close.

**Time ranges.** Besides Grafana's usual ones, the time picker on this page has **Today's trading hours** (9:15 to
now) and **This week (Monday 9:15 → now)**. The week starts on Monday whatever the browser's locale. Before the
open (before 9:15 on the day) the start is still ahead of now: Grafana flags the picker with a warning triangle but
the page still draws.

**Yesterday's trading hours** is the first button in the row under the chart, not a picker entry: a picker entry is a fixed
expression such as "yesterday 9:15 to 15:30", which cannot skip a Sunday or a holiday. The button looks up the last
session with minutes stored before today (so weekends and holidays are skipped), and opens the page on that session,
9:15 to 15:30 IST, with the symbol, detector and candle count you had. On a Monday it is Friday's. It leaves the
**Session** box on *All*: the range holds only that session, so that is what the chart shows, and widening the range
afterwards shows every session in it. Two hidden variables (`prev_from`, `prev_to`) hold the lookup and refresh when
the time range changes; a page left open past midnight catches up on the next range pick or reload.

The minute chart draws exactly the sessions ticked in the **Session** box, and the box lists only the sessions inside
the time range at the top. A session ticked by hand stays ticked when the range changes, as long as it is still in
the range, so after picking one, set the box back to *All* to see the whole range again.

The minute chart's **Candle size** box picks 1M, 2M, 5M or 10M candles, 5M to begin with. Candles are cut on the clock
from the 09:15 open, so a 5-minute candle is 09:15-09:19, then 09:20-09:24. A candle opens where its first minute
opened, closes where its last closed, and spans the highest high, lowest low and total volume of its minutes; VWAP and
the EMAs are read as they stand at its end, and your buys, sells and the detector's windows sit on the candle they fall
in (an average, if several do). A candle never spans two sessions, and a stretch with no trades (a thin stock's quiet
minutes, the pause before the closing auction) leaves a gap in the chart, not a longer candle; since August 2026 the
auction's single print, at 15:28 or 15:29, is a candle of its own at the end of the day. Nothing caps the number of
candles, so several sessions at 1M draw a great many: pick longer candles for a wide range. The weekly chart is not
capped: it draws one candle a week over the last six months, whatever time range is picked at the top.

**CPR levels.** The minute chart also draws the CPR (central pivot range) levels, worked out from the High, Low and
Close of the session before each one drawn. As with the *Previous close* line, every session has its own flat lines, and
there are none where the session before is missing for the symbol (or has no high or low). The levels, top to bottom:

| Level | Formula |
|---|---|
| R3 | R1 + (High − Low) |
| R2 | Pivot + (High − Low) |
| R1 | 2 × Pivot − Low |
| TC (top central pivot) | (Pivot − BC) + Pivot |
| Pivot | (High + Low + Close) / 3 |
| BC (bottom central pivot) | (High + Low) / 2 |
| S1 | 2 × Pivot − High |
| S2 | Pivot − (High − Low) |
| S3 | S1 − (High − Low) |

The three central pivots are dashed blue, the resistances (R) thin green and the supports (S) thin red. When the
session before closed in the lower half of its range, TC falls below BC: the two simply swap places.

Out in the open the chart shows the *Previous close*, VWAP, the 10 and 35 EMAs and the three central pivots, and
nothing else. The **Levels** box at the top is a multi-select with a switch for each line or set of lines:

| Tick | Ticked to begin with | Draws |
|---|---|---|
| R1 and S1 | | R1 and S1 |
| R2 and S2 | | R2 and S2 |
| R3 and S3 | | R3 and S3 |
| Central Pivots | yes | TC, Pivot and BC |
| Predicted CPR | | tomorrow's TC, Pivot and BC, in orange (below) |
| Last Day's High and Low | | the highest and lowest prices of the session before, in gold dashes |
| Previous day's close | yes | the dotted *Previous close* line |
| 10 EMA | yes | EMA 10 (below) |
| 35 EMA | yes | EMA 35 |
| 60 EMA | | EMA 60 |
| VWAP | yes | the day's volume-weighted average price |

Each is its own switch: untick *VWAP* or *Central Pivots* to take them off, or tick *Predicted CPR* without any other.
Grafana will not leave a multi-select empty, though: unticking the last choice puts the first, *R1 and S1*, back (and an
address with no valid choice opens on it too), so one choice is always ticked. R1 and S1 and the rest are not named in
the legend; hover a candle to read them. A support or resistance, and the last day's high and low, are drawn only on a
session whose price reached them, between that session's highest high and lowest low: Grafana scales the price axis to
every line drawn, and the far levels (R2 and R3, S2 and S3, or yesterday's extremes, on a quiet day) would otherwise
push the candles into a sliver. So none of them stretches the chart; they appear as the price gets to them, and on an
older session only the ones it touched are there. The *Previous close*, the central pivots and tomorrow's are drawn
whatever the range. The *Yesterday's trading hours* button keeps whatever both boxes are set to. R4 and S4 are not
drawn. Grafana keeps the box's last value in the address bar, so a tab or bookmark keeps its choice until the box is set
again.

**Tomorrow's central pivots**, in orange dashes (*Next day TC*, *Pivot*, *BC*), are drawn when *Predicted CPR* is ticked in the **Levels** box.
They are worked out on the fly from the newest session drawn, by the same formulas: its highest high, its lowest low and
the close of its latest minute. Today they move with the market, as the page reads again every minute; once the session
is over they are final, and they are the lines the next session draws as its own. Only the newest session drawn has them
(an earlier one's are already what the session after it shows), and they always fall within that session's own range, so
they never stretch the chart.

**Moving averages.** The EMA 10, EMA 35 and EMA 60 lines are exponential averages of the closes of the candles drawn, so
what they span follows the **Candle size** box: ten 5-minute candles are 50 minutes. Each new close counts for
2 / (N + 1) of the new value (2/11, 2/36, 2/61) and the average before it for the rest; the first value is the plain
average of the first N closes. They do not restart each session. The chart runs the averages through the six sessions
stored before the first one drawn (which are not drawn), so a day's first candles are measured against the lines the
day before ended on. Six sessions are long enough for the start of that run to fade out: against an average run from
the very first stored session the difference is about a hundred-thousandth of the price at worst (the 60 EMA of
10-minute candles). Only for the earliest sessions stored is there no line until N candles exist. The EMAs weigh each
candle's close alone, volume does not enter them; VWAP, which weighs prices by volume, restarts every session.

**The same stock on the other pages.** Under the minute chart, a row of buttons opens the symbol picked on **CAN
SLIM**, **Wedge Pop**, **Stock Trend** and **Company Details**. Stock Trend has the same row under its daily candles
(**Candles and Calls**, **CAN SLIM**, **Wedge Pop**, **Company Details**), CAN SLIM under its chart of the symbol
(**Candles and Calls**, **Stock Trend**, **Company Details**, **Company Announcements**, **Wedge Pop**, after its own
**Daily** and **Weekly**), and Wedge Pop has **CAN SLIM** at the end of its row. A button
takes the symbol along, and the detector between Candles and Calls and Stock Trend, which both have that box. It does
not take the time range: each page opens on its own, because today's minutes would be a single candle on a page of
daily ones. CAN SLIM and Wedge Pop list their own stocks first (the last scan's, the ones with a signal), then every
other stock the scans read, so a symbol brought from another page is always in their box; Company Details lists only
the companies whose page has been read. A stock outside a page's list opens as itself with empty panels.

**Change since the last close.** Hovering a candle on any daily or weekly chart (Stock Trend, CAN SLIM, Wedge Pop,
Setups, and Candles and Calls' weekly candles) shows **Change since last close**: how far that candle closed from the
close of the one before it, the previous session's or, in weekly candles, the previous week's, in %. The value is green
when the close rose, red when it fell (with its minus sign) and grey when it did not move; Grafana has no way to put a
plus sign on a number, so the color carries the direction. The first candle drawn has one too: the close before it is
read before the range is cut. The minute candles on Candles and Calls do not have it.

**CAN SLIM and Wedge Pop at the top.** Every page that links to CAN SLIM at its top links to **Wedge Pop** beside it.
On a page with a Symbol box (Company Details, Announcements, CAN SLIM, Wedge Pop, Setups) those links, and **Setups**,
open on the symbol picked; among CAN SLIM, Wedge Pop, Setups and Stage 2 the Sector box goes along too. From Announcements with
several symbols or All picked, the page opens on its own first stock. On
Stock Trend the **CAN SLIM** tile at the top says whether the stock is in that scan before you click.

**Why F&O stocks have no candles after 15:15.** Since 3 August 2026 NSE runs a closing auction for stocks in the F&O
segment: continuous trading stops at 15:15 and there is one more print, at the close (15:28 or 15:29), carrying the
auction's volume. Groww's minute data is the same, so there is nothing to fill. Because of the rule above, that print
is a candle of its own at its own minute; before, it was folded into the candle drawn at 15:15 and the chart seemed to
end there. Stocks outside F&O trade on to 15:29.

One thing the box cannot change: the chart's time axis always spans the time range picked at the top. A single
session shown on a three-month range is a thin strip at the right edge however many candles it has, so narrow the
range to the sessions you want to look at.

**Company details, under the charts.** For the symbol picked, Candles and Calls ends with what screener.in says
about the business: the fundamentals (market cap, P/E, P/B, debt/equity, ROE, ROCE, EPS, dividend yield, book and
face value, and the 52-week range), revenue and net profit for the last eight quarters, growth over the trailing year
and three years, who holds the shares over the same quarters (promoters, FII, DII, public), and what the company does.

They come from the company's public page, which `evening.sh` no longer reads: `ops/bin/screener-sweep.sh [PAGES]` reads
the next PAGES of them (600 each weekday from 09:00, by `com.stockanalyzer.sweep`, enough to come round the whole market once a week; a hand run takes any number, default
100), one every 20 seconds because screener.in refuses a faster pace, in a rotation over every stock the database holds, the listings on BSE alone included (asked for by their BSE scrip code, which is how screener.in files them; one without a code is left out). Never-read companies come first (those you have traded ahead of the rest),
then the oldest copies, and a company just read goes to the back of the line, so none is read twice before all the
others have been, over as many runs as it takes. **Fetch company details**, at the top of Company Details, shows the
command that reads the company picked now (`ops/bin/company.sh details RELIANCE`, which runs `CanSlimMain profiles
--symbol RELIANCE`): Grafana cannot run it, so paste it into Terminal on the Mac and refresh the page. Until a company has been
read its panels are empty, and **Read on** says how old each copy is, since nothing refreshes them on a schedule.

*Announcements and concalls.* After the shareholding, Company Details lists the company's latest filings, newest first, each
with its time, the exchange it came from and, for NSE's and BSE's, the green or red mark the Announcements page gives it. Those
rows are the exchanges' own feeds (the same filings as the Announcements page, read every 15 minutes), so a filing both carried
is listed once. Beneath them, screener.in's five latest filings from its page, with the line it writes on each (a merger, an
order won, a change of CFO; routine filings have none), fill in what the feeds do not hold: the feeds were kept from early
December 2026 on and give no history before, so an older filing, or a quiet company's, comes from screener.in. A screener.in
filing within two hours of an exchange one is the same filing and is left out. Click a subject, or the **Filing** column
beside it (**PDF**, or **File** for another kind such as an NSE XBRL page, as on the Announcements page), to open the
filing on the exchange's site (a link screener.in gives to its own site opens there). Beside
them are its latest earnings calls, with links to their transcripts and presentations when screener.in has them, and
recordings.

Under them is screener.in's AI summary of the latest call, its headings and the points under each, as written. Those
are read on request only: the screener.in account may open ten summaries in thirty days, and the same allowance serves
your own reading on the site. **Fetch concall summary**, under the summary and beside that warning, shows the command
for the company picked, to paste into Terminal on the Mac: `ops/bin/company.sh summary INFY` (which runs `CanSlimMain
summary --symbol INFY`) reads the latest call's (`--call 2026-07` another listed call; one already held is not read
again unless `--again`) and says how many of the ten are used. It needs the
signed-in session: sign in at screener.in in a browser, copy the `sessionid` cookie, and put
`SCREENER_SESSION_ID=...` in `~/.stock-analyzer.env`; when it expires the command says so (exit status 3).

Every symbol the database holds (the whole market's daily bars, and any stock you traded outside `symbols.txt`) gets the
same details from the same sweep, tracked or not. A refusal from screener.in only ends that run and the rest waits for the
next, so a throttle delays it and never loses anything. (A hand-run `CanSlimMain profiles` with no `--symbol` or
`--sweep` still reads the tracked symbols and then a few others by the older `company.profile.*` settings, but nothing
schedules it.)

Market cap, P/E, P/B and dividend yield are not the page's figures from the day it was read: they are restated at
the latest price this database holds (today's last candle, else the last session's close) from the figures that do not
move with it: earnings per share over the trailing twelve months, book value, the share count and the dividend per
share. A loss-making company has no P/E, and shows none. Debt/equity is borrowings over equity capital plus reserves in
the latest balance sheet.

Three things on a typical stock page are not here: market depth and the circuit limits are exchange data that
screener.in does not carry, and the industry P/E, which screener.in loads separately from the company page.

**Company Details** — the same screener.in reading on a page of its own, one symbol at a time, with more of it. Pick
a symbol (the list is every company whose page has been read), or follow *Company Details* under the main chart on
Candles and Calls, Stock Trend or CAN SLIM, which takes the symbol along. *Candles and Calls*, *Stock Trend* and *CAN
SLIM* at the top of this page open the same symbol on those pages.

- *What the company does*: its classification, the description, the last quarter it reported results for, the last
  shareholding pattern filed, and the day the page was read. The panel's corner links open the company on
  screener.in and on Candles and Calls.
- *Valuation* and *growth* tiles: the fundamentals described above, at the latest price, plus the latest quarter's
  revenue and profit against the same quarter a year earlier and its net margin.
- *Quarterly results*: revenue and net profit, earnings per share and net margin for the last eight quarters, and a
  table of them, newest first, with each quarter set against the same quarter a year earlier (YoY, which takes out
  the seasons) and the quarter before (QoQ). Quarters are paired by date, so a quarter missing from the page leaves a
  blank instead of comparing with the wrong one; the oldest four have no year-earlier quarter among the eight. A
  change against a loss or a zero is blank too, because a percentage of it means nothing.
  At the end of the section, the *cash flows*, a financial year at a time (companies publish them with the yearly
  accounts, not each quarter), from screener.in's Cash Flows table, the latest ten years: a chart of cash from
  operating, investing and financing activity and free cash flow, and a table of them, newest year first, with the
  year's net cash flow and CFO/EBITDA (operating cash as a share of operating profit: how much of the profit came in
  as cash; green from 80%, red below zero). Operating and free cash flow are green above zero and red below. A company
  shows them once its page has been read since they were first kept (`company_cash_flow`, v48): by the daily sweep, or
  the Fetch button.
- *Shareholding*: who holds the shares quarter by quarter (with government and other holders, so a bar adds up to
  100%), the number of shareholders, and the change over the last quarter and the last year in percentage points
  (promoters 63.8% from 66.4% is −2.6). Green and red show only which way it moved. Each change is against the
  newest pattern filed three to five months (or twelve to fourteen) before the latest, named in *Since*: a company
  that issues new shares files an extra pattern between quarter-ends (an Oct 2026 after its Sep 2026), and that one
  is compared with Jun 2026 and Sep 2025. A company that files every half year has no change over the quarter.
- *Compared with the other companies*: one row per company read, the symbol picked first, then the others in its
  industry group (the first two levels of the classification, so banks with banks), then the rest of its sector,
  then everyone else, each largest first. Click a symbol to show it on the page; sort by any column; filter by
  industry.

It shows only what is stored: eight quarters, the latest ratios and the shareholding. Annual results, cash flows,
the rest of the balance sheet (only debt to equity is taken from it) and screener.in's own peer table are on the
company's page but are not read.

**Stock Trend** — one stock's daily candles with their 5-, 20- and 50-day averages, its trend, RSI and beta, supports
and resistances, and where its price sits in its own range, beside how much of the market rose. Everything about the
stock comes from the daily bars kept for the whole market (the chart on CAN SLIM reads the same ones), so every stock
has it, tracked or not, as far back as those bars go. Their close, high and low are the exchange's official ones, as on
Groww's daily chart. The CAN SLIM scan fetches the bars each market evening, so during the market day the newest candle
is the previous session's. Each reading starts once its window is full: the 50-day average after 50 sessions, the
52-week range after 252 (the year CAN SLIM measures the distance from the high over). Beta is measured against the
market CAN SLIM reads (NIFTYBEES, a NIFTY 50 fund) over the last year of sessions, so it compares with a published NIFTY
beta. The **CAN SLIM** tile, beside Beta, is the one thing there that comes from the scan and not the daily bars: the stock's
CAN SLIM letters (a dash for each it fails) and RS rating (green from 80, as on CAN SLIM) from the last scan, or *Not scanned*
for a stock that scan did not read, which is most of the market, because the scan keeps to the stocks that rank high enough
for a company page to be read, plus the tracked and traded ones. It is the same list as CAN SLIM's own symbol picker, so
*Not scanned* is also what you would find there: a stock missing from the picker has nothing to show. Click either value, or
the link beside the title, to open the stock on CAN SLIM. The trend, RSI and pivots are the same arithmetic as the evening's trend-score shortlist (under Watchlist below).
Market breadth is still the tracked stocks', the universe that shortlist ranks. The time picker offers three months and longer only (3 and 6 months, 1 and 2 years),
because a few weeks of daily candles say little about a trend.

*Liquidity*, between the candles and the RSI chart: the screen from the liquidity slide for the stock - a close above ₹25 and at most ₹10,000, a
market cap of at least ₹300 crore (from its screener.in page, once read) and at least ₹5 crore traded on the latest
session - and its turnover, the average volume of the last 20 sessions times their average close, against your largest
position: it should be 10 to 20 times that, so a position can be taken and left without moving the price. Beside it,
the value traded each session, the turnover line, the ₹5 crore line and 10 and 20 times your largest position. That is
the amount in the **Largest position** box at the top (kept only in the page's address, never in a file), or, left
blank, your largest buy order of the last 90 days in the journal, an order's fills together, across the accounts.

**CAN SLIM** — the market's direction and distribution-day count across the
top, then the lists: breakouts and setups about to break out (stocks that passed
the screener.in query) side by side with the strong charts the buy rules do not flag, and rallies that have ended (stop losses, heavy-volume
breaks of the 50-day average, climax runs). Click a symbol for its daily chart
with the 50- and 200-day averages, the pivot and every scan's reading of it; the
full score sheet, letter by letter, is at the bottom. The **Daily** and **Weekly**
buttons under the chart switch it between a candle a day and a candle a week,
keeping the symbol and the time range; the others open the stock on Candles and
Calls, Stock Trend, Company Details and **Company Announcements** (its filings on
the Announcements page, over the last 3 months). The ranges offered run from 7 days
to 2 years. A week (Monday to Friday, a Muhurat Sunday
included) is drawn at its first session: the first open, the highest high, the
lowest low, the last close and the week's volume. The averages stay the 50- and
200-day ones, as they stood at the week's last session, and a buy or sell signal
marks the week it fell in.

**Results and announcements**, under the buttons: what the company told the market, on the same days as the candles
(both charts' axes are the same width, so a day on one is straight above the same day on the other), to read a swing
against the news that came with it. A quarter's **revenue** (left axis) and **net profit** (right axis), screener.in's
figures as on Company Details, stand on the day its results were filed: the first results filing after the quarter, among
NSE's and BSE's feeds and the latest filings screener.in lists for the company (a notice of the meeting, a trading-window closure, a
call transcript or a newspaper copy does not count). A quarter with no such filing held is drawn **pale, at the latest day
the rules allow**: 45 days after the quarter ends, 60 after March (the year's results), so the market may have heard
weeks earlier; the exchanges' feeds fill in the true day for every result from the day they were first read. The announcements and
the results are gathered into **windows** of a few days (about a sixtieth of the range shown, so six days on a year; one
day on three months or less). A window with anything in it is shaded, with a coloured bar at the foot of the chart as wide
as the window: hover the bar to read everything in it together, in order, each with its time (at most 15, then how many
more). It is red when any of it is bad news, green when any is good news (as marked on the Announcements page), purple for
results with neither, and grey otherwise; a BSE filing that is a copy of an NSE one is listed once. Before the exchanges'
feeds were first read, the filings are the ones screener.in lists, unmarked.

The chart marks the **pivot**, the price a breakout has to clear: a base's high. A purple dot, the **pivot point**, is on
the session that made that high, and the dashed pivot line runs from there. A large dot then marks the session that closed
above it: light blue for a **breakout** (at least 1.4 times the 50-day average volume), yellow for **cleared pivot, light
volume** (less than that: the price got through without the buying a breakout needs, so it is no buy). Hovering that
session reads its volume against the average. These are the same levels and days as in *Strong charts the buy rules do
not flag* and the buy list; once a pivot is crossed its high is found from the bars, as the scan finds it.

The chart boxes the **bases**: a translucent yellow rectangle from the bar of a base's high (its pivot) to the day the base
ended, between the pivot and the lowest low inside it, so its height is the depth the scan reports. A box is drawn for the
base the stock is in now (to the latest bar) and for each base a breakout cleared (to the breakout day), so a stock that
has not broken out shows one box and one that has shows the bases behind its breakouts. Hovering a bar inside a box reads
its pivot and low. Two boxes that meet or overlap are drawn as two pairs of lines. The scan stores them with each run (for
the stocks it scores), from the daily bars held; `CanSlimMain bases` marks them again for the stocks the latest scan scored,
from the bars alone, with no broker or screener session. The rules are the scan's own (docs/CANSLIM.md, *Bases and pivots*).

The **Sector** box at the top narrows the page to the sectors picked (several at once; **All** by default): the signal
counts, the three lists and the symbols to pick from. The sectors are the NSE's 22, the ones NSDL reports FPI investment
by, so the Institutional Investment page's sector flows line up with them, and every list shows each stock's sector. A
company's sector comes from the industry on its screener.in page (the last level of its classification, looked up in
`src/main/resources/sector-industries.csv`), so a company whose page has not been read yet, or whose industry the list
does not have, is **Unclassified** until the daily sweep reads it. The Symbol links and the Daily and Weekly buttons keep
the sectors picked.

**Volume colors**: the volume bars under Stock Trend's and CAN SLIM's candles are colored by how each day's volume
compares with the stock's own; the candles keep their colors.

- **Red or green**: an ordinary day, red when the stock closed below the previous day's close, green otherwise. A bar
  can differ from its candle, which compares the close with the day's own open.
- **Light blue**: at or above the 90th percentile of the last 20 sessions, the day included (one of the two heaviest).
- **Yellow**: at or below the 10th percentile (one of the two lightest).
- **White**: a bull snort. The day's range (high to low) is at least 5% of the previous close, and the close is in the
  top third of that range and above the previous close, on at least 3 times the average volume of the 50 sessions
  before it (so a stock needs 50 sessions of history first). White wins over the other colors, but a bull snort that is
  also the highest volume of the last three or twelve months shows both: its white bar has a narrow light-blue core, and
  hovering the day names both (*Bull snort* and *Also the highest volume in 3 months* or *in 12 months*).
- **Q** (a light dot above the bar): the highest or lowest volume since the same date three months back.
- **Y** (an orange dot): the same over twelve months. Y wins over Q. On a white bar, hovering says which.
- **Magenta glow** behind the bar: over 1 million shares traded, and a close at least 4.95% above the previous close.
  The bar is 4.95% rather than 5% so that a 5% upper circuit counts: the limit price is rounded to the tick, so such a
  day can close 4.99% up.

On the weekly candles of CAN SLIM, Wedge Pop and Setups the same rules compare weeks: a week's close against the week before, 20 weeks for light
blue and yellow, the 50 weeks before for a bull snort's volume, a week's total for the 1 million of the glow.

Percentages are rounded to six places before they are compared, so a move of exactly 5% (or 4.95%) counts. Q and Y start only once
the daily bars reach back that far. Grafana can't write text on a chart, so the legend names
the dots, and hovering a day names its bar. The candlestick panel colors its own volume bars only by the candle, so
the volume is drawn again as one bar series per color on the volume's scale, and the panel's own bars are made
transparent.

**Bonds and Commodities** — in the **Market** menu, for what outside the market moves it
most: US yields, which FII money answers to; crude, which India imports; and gold and silver, where money goes when it
leaves shares. Buttons across the top open today's prices: the US 10- and 2-year yields, Brent and WTI on CNBC, and
MCX crude, gold and silver on Groww. Under them, each series' latest daily reading and date, and its move over a month,
three months and a year (basis points for a yield, percent for a price); then the yields with the 10-year less 2-year
gap, Brent and WTI, and MCX crude, gold and silver, over the range picked. `CanSlimMain markets` reads them each
evening: the yields from the US Treasury's own daily yield curve file, the evening after the US trading day; Brent and
WTI from the EIA's daily spot prices in the open oil-prices dataset (github.com/datasets/oil-prices, public domain),
which refreshes them weekly, so they run about a week behind; and MCX crude oil, gold and silver from Groww's daily
candles of their futures, the close of whichever contract traded most that day, up to the day before. Gold and silver
are shown per troy ounce (MCX quotes gold per 10 grams and silver per kilogram). Groww has candles only for contracts
still trading, so the MCX history starts when the oldest of them was listed, a few months back, and grows each evening.

**Institutional Investment** — in the **Market** menu, for what the big institutions
are doing with Indian shares: foreign portfolio investors (FPIs; NSE calls them FIIs) and domestic institutions (DIIs:
mutual funds, insurers, banks, pension funds). Buttons across the top open NSE's FII/DII page and NSDL's latest and
archived FPI reports. Under them, each FPI flow's net buying in rupees crore on its latest day, and summed over the last
five days, the month and the year (green buying, red selling); FPI equity a day with its 20-day sum; FPI equity a month,
on the exchanges and through the primary market (IPOs, placements) stacked; FPI debt a month, beside FPI equity a
fortnight by sector (below); and, from the index futures each group holds at a day's end, the share held long (above 50,
net long) for FIIs, DIIs, proprietary traders and clients. `CanSlimMain markets` reads them in the same step as the yields and prices: NSDL's daily FPI figures from
its archive a month at a time (two years back the first time; a reporting day covers the trading day before it); and
NSE's participant-wise open interest file for each trading day (a year back the first time,
`markets.participant.oi.history.days`), which NSE posts in the evening, so `flows.sh` reads it again at 19:30 and 22:00
and a day's positions are on the page that evening. NSDL's site refuses the default names HTTP libraries send, so these
requests, like the other market reads, carry the app's own name.

NSE's provisional FII and DII cash-market figures are not read: NSE shows them only on its website, whose terms forbid
automated collection (the button at the top opens NSE's page). The days read before December 2026 stay in
`market_series` (`FII_CASH_*`, `DII_CASH_*`) but no panel shows them.

The same flows **by sector**, the NSE's 22 that the CAN SLIM page filters by. At the bottom, two tables side by side.
On the left NSDL's fortnightly
report of FPI investment by sector: what FPIs bought less sold of each sector's shares in the latest fortnight, the one
before, the last three months and the last twelve, what they held at its end and that sector's share of it, with all 22
together on the first row, which names the report's date (NSDL publishes a report a few days after each 15th and month end;
the run reads each new one once, two years back the first time). The chart beside FPI debt higher up stacks each
fortnight's buying and selling by sector, buying above the line and selling below; click a sector in the legend to see
it alone. On the right, an **estimate** for both FIIs and DIIs, since nobody reports domestic institutions by sector: from each company's shareholding pattern on
its screener.in page, the sector's FII and DII share at the end of the latest quarter most companies have filed (weighted
by market value), how many points it moved over the quarter, and the change times each company's market value added up,
roughly what changed hands at today's prices. Only companies whose page has been read count, and their own FII category
(FPIs and others) will not match NSDL's figures.

**Announcements** — in the **Market** menu, and opened on a stock from the **Company Announcements** button under the
charts of CAN SLIM, Wedge Pop and Setups and on Company Details, for what companies have told the exchange:
the announcements of listed companies on NSE and BSE (main boards and SME), each filing once, newest first, with the
exchange's line on it, a link to the document, and a green or red mark. It opens on the last 3 months; the ranges offered run from 7 days to a year.
Boxes at the top narrow it by **sector** (the 22, as on CAN SLIM), **symbol** (every stock the database holds, and any
other company that has filed, in the sectors picked: one with nothing filed in the range shows an empty list, so a link
from another page always lands on the company it names; first after *All*, **CAN SLIM symbols** picks every stock on
CAN SLIM's buy-signal, strong-chart and ended-rally lists after its last scan, and **Wedge Pop symbols** under it
every stock on Wedge Pop's three lists (buy range, near the pivot and pulled back; popped in the last 10 sessions; sell
signals of the last 5); any symbol picked beside either is added), **subject** (NSE's, such as *Bagging/Receiving of orders/contracts*; a BSE filing takes the one its headline
names) and **impact**. Above the list, the counts for the range picked and a bar a day, stacked green, red
and grey. Between the chart and the list, buttons open the stock picked on **CAN SLIM**, **Wedge Pop** and
**Company Details**.

- **Summary**: NSE's line on the filing, which for most says in a sentence or two what the document is about, or for a
  filing from BSE's feed, the company's headline. No model runs here, and nothing is paid for.
- **Subject**: NSE's. BSE gives none, so a BSE filing takes NSE's name for the kind its headline names (a press release,
  a newspaper copy, a takeover-code disclosure, a board meeting: `BseSubject`), else *Updates*.
- **Impact**: green for news that improves how the company looks (an order won, a rating upgraded, a plant commissioned,
  a buyback, a dividend), red for news that hurts (a regulator's action, a penalty or tax demand, a default, an
  insolvency, a director's resignation, a rating cut), blank for the routine (newspaper copies, meeting notices, analyst
  calls, allotments) and the unclear. Rules, not a model (`AnnouncementMarker`): the subject settles it where it can,
  and otherwise the line's words are weighed, good signs against bad. *Why marked* names what decided each one;
  `CanSlimMain announcements --remark` marks everything held again after the rules change.
- **Filing** opens the document on the exchange's site: a PDF, now and then a ZIP of NSE's machine-readable filing.
- **Exchange**: whose feed the filing came from: *NSE*, *BSE*, or *NSE, BSE* for an NSE filing whose BSE copy is not
  listed again.

The filings come from NSE's announcements feed (`nsearchives.nseindia.com/content/RSS/Online_announcements.xml`), one of
the RSS feeds NSE publishes for reading by machine; nothing is read from NSE's website itself, whose terms forbid
automated collection. The feed holds only the latest filings, so `ops/bin/announcements.sh` reads it every 15 minutes,
all week (companies file in the evenings and at weekends too), and at 23:58, keeping what it has not seen: the page
starts on the day it was set up, with no archive before. The feed names companies, not symbols; NSE's lists of listed
companies (`EQUITY_L.csv`, `SME_EQUITY_L.csv`, archive files read again twice a day) give the symbol, and a filing whose
company is not on them yet (one listed that morning) gets its symbol when they are next read. Funds' daily NAV notices,
most of the feed, are left out; a trust's or a debt-only issuer's filings are kept but not shown.

BSE's filings come from BSE's own RSS file of the day's announcements (`www.bseindia.com/data/xml/announcements.xml`,
"BSE - Latest Corporate Announcements"), read on the same runs, asked for compressed (about 100 KB of its 2 MB). It holds
every filing of the day so far and starts afresh each day, so the 23:58 read closes the day. It names each filing's
security by BSE scrip code: Groww's instrument list tells which codes are equity shares (most of the feed is funds' units
and bonds, left out) and gives each its ISIN, which finds the company's NSE symbol in NSE's lists, so both exchanges'
filings sit under one symbol; a company NSE does not list is under its BSE symbol (unless that is an NSE company's
symbol: then it is left out, as the whole-market scan leaves it out). A company on both exchanges files each document with
both, a few minutes apart and in each exchange's own words, with no number they share: after each read, a BSE filing is
taken for the same company's NSE filing nearest to it within 30 minutes, each paired once (`Twins`), and is not listed
again. What stays is what NSE's feed lacks: the filings of companies only BSE lists, the takeover-code disclosures BSE puts
out, and a filing NSE's feed did not carry. Each read of either feed is logged in `announcement_read`, with the oldest and
newest item the feed held, which shows whether reads come often enough.

**Market Watch** — in the **Market** menu, for the state of the market as a whole and which way its leadership is
turning.

*The whole market's breadth* comes first: of every listed NSE and BSE equity the nightly scan prices (each company once,
the main boards; about 2,800), the share that closed above its own 10-, 20-, 50- and 200-day average and the share below
(a stock counts for an average once it has that many sessions; a close equal to its average is neither), with the change
over five sessions. An average is **+** when more stocks are above it than below. The short term (10 and 20-day) and the
long term (50 and 200-day) are each both +, both - or one of each, and the grid of the two puts the market in one of four
states: **strong or overbought** (all four +, dark green), **weak or oversold** (all four -, dark red), **improving or
strong but weakening** (light green: the short term both + while the long term is not, or the long term both + with the
short term mixed) and **worsening or weak but strengthening** (light red: the rest). The state comes first, a session
at a time, with the grid in its (i); hover a session for where it sits in the grid (each pair of averages both +, both -
or one of each, with the share of stocks above each). Under it, side by side, the latest session's shares as a table
and the share above each average as lines. A session is drawn for an average once half the stocks with a bar that day
have that many sessions behind them.

*Then net new highs*: a session's new highs less its new lows. A new high is a day's high above every high of the
**time range picked** at the top of the page before it, a new low a low below every low of it: *Last 3 months* compares
each day with the 3 months before it, *Last 1 year* with the year before it (TradingView's 52-week highs), and a range
typed in or zoomed to on the chart sets its own window (its length in days, rounded). A stock counts only once that much
of its daily bars lies behind the day, so a stock listed since is left out rather than making a new high every day. Net new highs above zero three sessions in a row is a **positive bias**, shaded green from the third of them for as
long as the run lasts; below zero three in a row a **negative bias**, shaded red. A day with as many highs as lows ends a
run, and a day is marked as it is confirmed, so none changes colour later. The definitions are those of the *NSE Net
New Highs* indicator on TradingView. A table gives the latest session for the **Whole Market** first (every stock whose
daily bars are held, the same stocks as the breadth; about 2,300 of them have a year of bars, 2,700 three months) and then each index's
members: the highs, lows, net new highs and their 10-day average, the bias, the run it is in and the index's RSI (the
whole market is no index, so it has none). Beside it, the whole market's net new highs as a chart (green bars more highs,
red more lows, the 10-day average as a line; hover a day for the counts and net new highs as a share of the stocks
counted). Under them, also side by side, the whole market's **advances and declines**: each session, how many stocks closed above their own
previous close less how many closed below it (green bars more up, red more down; hover for the counts, and how many
moved 2% and 5% or more each way, a move of exactly 2% or 5% included, so a stock that hit its band counts; the same
stocks, so SME listings are left out). Each chart has a single bar series: with two, Grafana adds an empty point a session after
the last, which hovers as today with the last session's figures. The daily charts draw a session from the start of its
own day, so the last one ends before today, and the hover names the day. Both charts run to the last session whose bars
are in. The advances and declines are counted from the bars once, in the evening batch, by `CanSlimMain marketwatch`
into `market_session`, so that chart reads a row a session. The new highs and lows over the page's own ranges, 3, 6 and
12 calendar months (as Grafana counts them: 18 Dec less 3 months is 18 Sep), are counted the same evening by
`CanSlimMain marketwatch` into `high_low_session` (a row a session, window and scope: the whole market and each index)
and `high_low_stock` (the stocks that made one on the latest session, for the list), a couple of seconds' work, so the
chart, the table and the list read them at once. A range of about that length (89 to 92 days, 181 to 184, 365 or 366)
reads the stored rows; any other (typed in, or zoomed to) is worked out from the bars as the page loads, about 2
seconds for the whole market over a year, and so is every range until the evening batch has stored them
(`market_session` still keeps the 52-week counts). Beside the advances and
declines, **today a minute at a time**: while the session is on, the market-day daemon reads Groww's last price of every one of those
stocks at the start of every minute, a reading a minute (`marketwatch.live.interval.seconds`, 60; about 57 calls of 50
stocks, on a limiter of their own, `live.data.rate.limit.*`, since Groww meters live data apart from the candles the
monitor reads) and counts how many are above and below their previous session's close, and how many 2% and 5% or more
each way (on hover); a stock not yet traded today counts as unchanged. It keeps each stock's latest price too
(`live_price`, the session under way only). The chart runs from 09:15 of the latest session read to now, or to 15:30 once it has closed (two
hidden variables, `live_span` and `live_shift`, place it, as Grafana takes a panel's range only as a length back from
now). The page refreshes every minute, so the chart takes each new reading as it comes. The last
`marketwatch.live.keep.sessions` (10) sessions of readings are kept. Under the two, **the moves by sector or
industry**: a pie of the stocks that moved as the *Move* buttons on its left pick (2% or 5% or more up or down, or any rise or fall,
each against its own previous session's close), split by the company's sector or its industry (*Group by* buttons: screener.in's
classification, the industry being its last level, the one the sector comes from; a company whose page is not read yet
is Unclassified), over the sessions the *Date range* buttons pick: today (the session under way, from the daemon's prices,
until the evening batch counts the day from its bars; when the market is shut, the last session), the last 5, 20 or 60
sessions, or those within the page's time range. The *52-week high / low* buttons keep only the stocks whose
price that session was within 2% or 5% of its 52-week high or low (the last 252 sessions; a stock with a split
or bonus inside them is left out), or every stock (*Any*). Over several sessions a stock counts once for each session it moved
so, so the slices are moves rather than stocks. The list beside it gives each slice's moves and share, largest first.
Under the pie, the total: how many companies moved so (a company once, however many sessions it moved on), then the
moves when there are more of them, every slice counted whatever slices are picked.
On the right, **the stocks behind the chart**: a table of the stocks the pie counts, biggest moves first (up to 3,000), each
with its company, move, price, sector or industry and session, the symbol linking to CAN SLIM. Clicking a slice picks it, so the
table lists only its stocks, and the slice is marked with a tick in the list; clicking another picks it as well, and clicking a
picked slice drops it; *Show all* (and the *Group by* buttons, since a sector is not an industry) clears the pick. The picks
live in the hidden `moves_pick` variable in the page's link: a click's link adds the slice's name after the picked ones, and a
name that appears an even number of times is not picked (a link cannot test whether a slice is picked). Grafana cannot tell a
Ctrl or Cmd click from a click on a slice, so there is no modifier: a Ctrl or Cmd click opens the same link in a new tab.
The three choices are buttons to the left of the chart rather than boxes at the top of the page, as they change only
this chart (Grafana has no boxes of a panel's own): each opens the page again with its choice, keeping the others, the
Charts show box and the time range, and the one picked is marked (hidden `*_look_*` variables colour it).
*An index instead of the whole market.* Tick an index in the latest session's table (the **Chart** column, ⬜/✅, or
click its name), or pick it in the **Charts show** box, and the market's state, the averages table and chart, net new
highs, advances and declines and today a minute at a time count that index's members instead, each title naming it;
tick it again (or the Whole Market row) for the whole market. The pick is the `scope` variable in the page's link. The
evening's `CanSlimMain marketwatch` counts each index as it counts the whole market, from its members' daily bars, into
`index_breadth` and `index_session` (a stock in two indices counts in each; net new highs, worked out as the page
loads, take the index's members the same way), and the daemon counts each index's members
priced each minute into `index_live_breadth`; the `v_scoped_breadth`, `v_scoped_session` and `v_scoped_live_breadth`
views put them beside the whole market's rows under `scope`. The moves by sector and the new highs and lows list stay
the whole market's.

Last, every stock in the whole market that made a
new high or low on the latest session, against the same range (the same stocks as the Whole Market row, so its highs and lows add up to
that row's), with the indices each belongs to, each linking to CAN SLIM. The table's RSI column is
each index's own 14-day RSI (Wilder's, as TradingView's, from its daily closes at the broker,
`marketwatch.index.symbol.<NAME>`).
The indices are `marketwatch.indices` (NIFTY 50, SENSEX, NIFTY 500, NIFTY MIDCAP 150 and NIFTY SMALLCAP 250).
`CanSlimMain marketwatch` reads each one's members every evening from NSE's list for it; the SENSEX is BSE's, which
publishes no such file, so its members are `marketwatch.members.SENSEX`, to be brought up to date when BSE reviews it in
June and December. The members are today's, so a stock that joined or left an index since changes its past a little.
The same step reads the daily bars the page needs and the scan does not keep: the CAN SLIM scan reads 400 days of every
stock, which puts a year (52-week highs) or 200 sessions (the 200-day average) behind only the last month or so. So for
every member and every stock of the market whose bars do not reach back `marketwatch.history.days` (760), it reads the
span before the first bar held, once: one request a stock, about 2,800 the first time (some 25 minutes); a stock listed
since is noted and not asked again. It also brings any member the scan missed up to date, reads each index's own bars
(two requests an index) and works the breadth out again from all the bars, a few seconds.

Market Watch, Bonds and Commodities and Institutional Investment are about the market as a whole, so they draw none
of the stock-specific markers the other pages do: no notes written on the charts, no noted buys or sells, and their
built-in notes layer is switched off (so they do not offer *Add annotation* either).

**Liquidity and Float** — in the **Market** menu, two lists of the whole market, and first the stocks on
both: low float yet liquid enough to get in and out, fewest free shares first, then the most traded. *High liquidity*: every
stock trading on the latest session whose average daily value traded over the last three months (its average volume
times its average close, to the latest session) is above the amount picked (₹8 crore by default; 5 to 100 offered),
most traded first, with its market cap and free float where its company page has been read. Volume is the stock's own
exchange's. *Low float*: companies whose free float, the shares neither the promoters nor the government hold, is at
or below the share picked (25% by default, the least a listed company must keep in public hands; 10 to 40 offered) in
their latest quarter's shareholding pattern (one up to about four months old, as a pattern is filed up to three weeks
after its quarter ends), fewest free shares first, with who holds the rest, the free-float market cap and the value
traded. The shareholding comes from screener.in's company pages, read by a daily sweep, a slow rotation over every stock
(`ops/bin/screener-sweep.sh`, 20 seconds a page), so the low-float list grows as the sweeps go on; the tile on the right
says how many companies it covers. Each symbol opens
Stock Trend.

**Wedge Pop** — in the **Setups** menu: Oliver Kell's Wedge Pop, the bottom that starts a
new uptrend, read each evening from the daily bars of every stock that trades enough (`WedgePopMain scan`, after the
CAN SLIM scan has stored them; the rules are in [docs/WEDGEPOP.md](../docs/WEDGEPOP.md)). A stock drops away from its
10- and 20-day EMAs, snaps back, and consolidates under them while they tighten and its volume dries up (the sessions
since the low trade no more, on average, than the 50 before it): that is the wedge, and its highest high is the
**pivot**. The pop is the first close through the pivot and back above both EMAs on 1.4x the 50-day
average volume or more, closing in the upper half of the day.

- **The tiles**, left to right, count the stocks near the pivot (within 5% under it), the ones that have pulled back in a wedge (more than 5% under
  the pivot), the ones in the buy range
  (popped in the last 10 sessions and up to 5% above the pivot), the ones that popped in the last 10 sessions, and the
  sell signals of the last 5 sessions. The Sector box narrows them, as on CAN SLIM.
- **The three lists** share one row, in the tiles' order (scroll a list sideways for its other columns):
  - the buy range, near-pivot and pulled-back stocks, in that order;
  - every pop of the last 10 sessions, with what has happened since;
  - the sell signals:
    - the pop failed: a close under the pop day's low, the **stop**;
    - wedge drop: a close under both EMAs;
    - reached the expected top.
- **The chart** draws the stock's candles with each day's volume along the bottom (colored as on CAN SLIM: heaviest and
  lightest of 20 sessions, bull snorts, the highest and lowest of 3 and 12 months, the magenta glow), both EMAs, each wedge as a yellow
  box up to its pop, the pop, the stop, and the **expected top**. The expected top is the high the decline began from (the highest of the 60 sessions before the
  low), which a wedge is classically expected to retrace to.
- **Hover a day** on the chart for its volume: the bar's color in words, how many times the 50-day average, that
  average, and the volume a pop needs (1.4 times it).
- **Under the chart**, on the same dates, CAN SLIM's quarterly results and announcements chart: revenue and net profit
  on the day the results came out, and each window of announcements shaded green, red, purple or grey.
- **The buttons under them**: **Daily** and **Weekly** switch the chart between a candle a day and a candle a week, as on
  CAN SLIM, keeping the symbol and the time range; the others open the stock on Stock Trend, Company Details,
  Announcements and CAN SLIM. A week is drawn at its first session (the first open, the highest high, the lowest low, the last close,
  the week's volume), with the 10- and 20-day EMAs as they stood at its last session; a wedge covers every week it
  touches, and a pop or a sell marks its week at that day's price. The volume against the 50-day average is a day's
  measure, so the tooltip gives it in Daily only. Clicking a symbol in the lists keeps the choice.
- **The table at the bottom** lists every pop found in the bars held, and how it ended.

The description of the pattern gives no numbers; the 5%, 1.4x and the rest are this project's (`wedgepop.*` in
`application.properties`).

**Setups** — in the **Setups** menu: the two scans' setups side by side,
and one chart to look at a stock with both. It opens on the last 6 months, and its time picker offers CAN SLIM's
ranges, 7 days to 2 years (the Watchlist's the same).

- **The Sector box** at the top narrows both tables and the symbols to pick from to the sectors picked (several at
  once; **All** by default), the NSE's 22 as on CAN SLIM, with **Unclassified** for a company whose page is not read
  yet. The chart is not narrowed: it draws the symbol picked.
- **The chart** draws the daily candles of the time range (6 months unless another is picked; up to two years, as far
  back as the bars held reach), with each day's volume along the bottom colored as on CAN SLIM. **Show on the chart** picks what else is drawn:
  - the 10-, 20-, 50- and 200-day EMAs (red, blue, purple, orange), each once there are as many bars as its length;
  - CAN SLIM's bases (light blue boxes);
  - Wedge Pop's wedges (light yellow boxes);
  - CAN SLIM's pivot (light blue dashes) from its pivot point (a light blue dot), with a blue dot on a breakout and a pale
    blue one on a close through it on light volume, as on CAN SLIM;
  - Wedge Pop's pivot (light yellow dashes) for the wedge the scan reads now, from its pivot point (a yellow dot), and
    every wedge's pivot point and pop (a green dot), as on Wedge Pop;
  - Stage 2's pullbacks (pink dots): the low of each session the Stage 2 scan read a pullback to an EMA.

  An overlay left out is dropped from the legend too.
- **The buttons under it**: **Daily** and **Weekly** switch the chart between a candle a day and a candle a week, as on
  CAN SLIM (the EMAs stay the daily ones, as they stood at each week's last session; a base or wedge covers every week
  it touches); the others open the stock on Company Details, Stock Trend, Announcements, Candles and Calls, CAN SLIM
  and Wedge Pop. **Last scan** beside them is the older of the two scans' last runs.
- **The setups table** lists the stocks in a setup in any scan's last run: the buy range, near the pivot, a pullback
  in the base or the wedge, a strong chart (CAN SLIM's strong charts its buy rules do not flag; Wedge Pop's popped and
  still in the trend), and extended. It also lists every Stage 2 stock: a pullback to an EMA (first in the list, with
  the buy ranges), near the 10-day EMA, or extended. **Stage 2 pivot** is the EMA it pulled back to, else the 10-day. A stock is listed only when it trades above every EMA chosen in **Show on the
  chart**, or under one by no more than **About to cross** (1, 2, 3 or 5%), so a close up through it is near. Each
  **vs EMA** column is green above the EMA, yellow up to 5% under, and red further.
- **The RS table** lists every stock the CAN SLIM market scan ranked, strongest first: the RS rating, the weighted
  return it ranks by, the close against the 50- and 200-day EMAs, and each scan's reading. The scan keeps every rating
  in `stock_rs` and the Wedge Pop scan every stock's EMAs in `stock_ema`, both replaced each evening. Until the first
  CAN SLIM scan after the page was added, the table lists only the stocks the scan scored in full.
  Its last five columns measure momentum, each a ratio to three decimals: **MDT** is the last close over the average
  close of the six months (126 sessions) up to it, and **MDT30**, **MDT60** and **MDT90** the same ratio a month (21
  sessions), two months and three months earlier, so MDT90 rising to MDT is momentum building. **TI90** is the average
  close of the last 7 sessions over that of the last three months (63 sessions). They come from
  `daily_bar` when the page loads. Prices there are not adjusted for splits and bonuses, so a ratio whose six months
  hold a close under 0.65 or over 1.5 times the one before is left blank (for TI90, its three months), as is one
  without six months of closes (three for TI90).
- **Click a symbol** in either table to chart it at the top, keeping the overlays, the margin, Daily or Weekly and the
  time range.
- **Watch**, the first column of both tables (and of the lists on CAN SLIM and Wedge Pop), puts a stock on the Watchlist
  or takes it off; see Watchlist below.
- **vs 52w high %**, in both tables (and in the lists on CAN SLIM, Wedge Pop and the Watchlist), is the last close
  against the highest high of the last 52 weeks (252 sessions, the year CAN SLIM's N measures over): 0 at the high, green
  within 15% of it, yellow within 25%, red further. It comes from `daily_bar` when the page loads and is blank when a
  close in the year is under 0.65 or over 1.5 times the one before, a split or bonus the prices are not adjusted for.
  On the Watchlist's **Held now** table it uses the live price while the market is open, so a price over the year's
  high reads 0.

**Stage 2** — in the **Setups** menu: the stocks in a strong, orderly uptrend, and the ones among them pulled back to an
EMA, the buy point. A stock is in Stage 2 when it is among the 200 highest MDT and the 200 highest MDT30 of the stocks
read, and its close is at or above the 10-day EMA, the 10-day at or above the 20-day and the 20-day above the 50-day.
The scan (`Stage2Main scan`, evening step 9b) keeps each session's Stage 2 stocks for about a year. The rules are in
[docs/STAGE2.md](../docs/STAGE2.md).

- **The Sector box** at the top narrows the counts, the two lists and the symbols to pick from, as on Setups.
- **The counts** across the top: pulled back to an EMA, near the 10-day EMA, every Stage 2 stock, and when the scan
  last ran.
- **Pulled back to an EMA: the buy point**: the stocks whose low reached the 10-, 20- or 50-day EMA (within 1% above it,
  or under it) while the close held the 10-day, strongest by MDT first. Each row shows the EMA (the **pivot**), how far
  above it the close finished and how near the low came, how far the close is under the 52-week high, the ranks by
  MDT and MDT30, the RS rating, how many sessions
  in a row the stock has been in Stage 2, and CAN SLIM's and Wedge Pop's readings.
- **Near the 10-day EMA, and extended**: the rest. **Near EMA 10** is a close within 3% above the 10-day EMA.
- **The chart** is the Setups chart with the pullbacks (pink dots at the low), opened on everything **Show on the
  chart** offers, as on Setups and the Watchlist, since the menus carry that choice from page to page. Under it are the buttons to the other pages, and a table of every session stored with the
  stock in Stage 2.
- Click a symbol to chart it; the **Watch** column puts a stock on the Watchlist.

**Watchlist** — the stocks you are following, with the chart of Setups. Tick a stock in the **Watch** column of any list
on Setups, CAN SLIM or Wedge Pop (⬜: not on it, click to add it; ✅: on it, click to take it off) and it is on the
Watchlist page at once; it is in the **Actions** menu, and the row under each of those pages' charts opens it on the
stock charted.

- **The chart**, on the left, is the Setups chart: daily or weekly candles with the EMAs, CAN SLIM's bases, Wedge Pop's
  wedges and both scans' pivots, chosen in **Show on the chart**, and the volume colored as on CAN SLIM. The buttons under
  it open the stock on the other pages, Setups included.
- **Held now, in both accounts**, at the top right: what each Groww account holds now (its latest holdings reading and
  the fills since, the same holdings as Candles and Calls), one row per account and stock, with the shares, the average
  cost, the price (live while the market is open, the last close otherwise), the day's change and the gain against the
  average cost, and each scan's reading. Click a symbol to chart it; tick ⬜ to put it on the watchlist. The **Symbol**
  box offers these stocks as well as the watchlist's.
- **The list**, under it, newest first: each stock's CAN SLIM, Wedge Pop and Stage 2 reading in their last scans (as on
  Setups, plus **Sell** for a sell signal), its RS rating, the close against each scan's pivot (Stage 2's: the EMA it
  pulled back to, else the 10-day) and the 10-, 20- and 50-day EMAs, and the day it went on. Click a symbol to chart it; click its ✅ to take it off.
- **Stop-losses: the stop to set beside your GTT**, across the bottom: each held stock's stop for the next session (the
  evening's, the same as its notification; see [docs/STOP-LOSS.md](../docs/STOP-LOSS.md)), the GTT trigger and limit
  to set for it, and the account's own stop-loss GTT at Groww (a sell GTT that fires on a fall; with more than one, the
  one nearest the trigger to set). **Set trigger** is the stop moved to the nearest multiple of ₹5 within 0.5% of it,
  else to the nearest whole rupee; **Set limit** is 0.5% under the trigger. **Check** says what to do in the Groww app:
  **OK**, **Set one**, **Change** with what differs (trigger, limit, qty against the shares held), or **Not held: cancel
  it** for a sell GTT on a stock no longer held. Nothing is set from the page: Groww takes GTTs through its API only from
  a registered static IP. The GTTs are read every 15 minutes from 08:00 to 23:00 (`ops/bin/gtts.sh`) and in the evening
  run just before the stops; **GTTs read** is when, and says when the latest try failed.
- **Gap alerts.** The market-day daemon sends a Mac notification when a stock on the Watchlist opens with a gap: its
  opening price (the pre-open auction's) above the previous session's high, *gapped up*, or below its low, *gapped
  down*, with how far it opened from the previous close and beyond that high or low. An open inside the previous day's
  range is no gap. It checks from 09:16 (a minute after the open) once a minute to the close, so a stock ticked during
  the day is checked too, once a day each; clicking the banner charts the stock on Setups. `watchlist.gap.alerts=false`
  turns it off.

*Where the list is kept.* Every dashboard reads `data/stock-analyzer.db` read-only (the datasource says
`_pragma=query_only(1)`), so the list lives in a file of its own, `data/watchlist/watchlist.db`
(`grafana/watchlist.sql`), which only the **Watchlist** datasource may write (`query_only(0)`). `run-local.sh` makes it
the first time. A Watch click is a link: it reloads the page with `change` set to `add` or `drop`, the symbol and the
page's time when the link was drawn (in ms, its stamp); the hidden `apply` variable writes it when its stamp is newer
than the symbol's last change, or the same stamp turns it back (two clicks before the page reloads its time), so the
Back button bringing an old link round again changes nothing. `watched` then reads the list for the Watch columns and
the page. A stock taken off keeps its row, with `watched` 0, for its stamp.

*The trend-score shortlist.* The Watchlist page used to show market breadth over the tracked stocks, a shortlist of the
five highest trend scores and that shortlist's scorecard. Each evening still writes the shortlist down (ops/README.md,
step 1b), and `v_watchlist_outcome` still scores it, but no page shows them now. What they were, and what was measured:

*The shortlist is a list to look at, not a forecast.* It ranks complete sessions only, as of the last full session, so
a session still in progress (or one ingested half-way) can no longer decide the order. Beside each symbol are the
stock's typical moves from its own open over its last 20 sessions: how far above and below the open it usually goes,
and the share of days it got 1% either way. A 0.6% or 1% sell target (`alerts.sell.targets.pct`) and a stop belong
against those numbers, not against a fixed figure.

*The scorecard underneath is the shortlist marked against what happened.* Each evening `evening.sh` writes the
shortlist down (`DailyAnalysisMain watchlist`; `watchlist.top`, 5 by default). The scorecard reads the pick's next complete
session from the stored sessions, so a session that is later re-ingested corrects its own result. It reports the
open-to-close and close-to-close move of the picks, each against the same day's average over every tracked symbol, and
how often a pick dipped 1% below its open. Evenings before the first live run are rebuilt from stored history
(`watchlist-replay`, marked as such), so the record starts on day one; a replay never rewrites an evening that was
logged live.

**What was measured, and why the page makes no promise.** On a year of daily bars for the liquid market (November 2025 to November 2026: 246
sessions, about 770 names a session, 181,798 stock-sessions; turnover of at least ₹10 Cr), the score did not separate
the next day's winners from its losers:

| | next session, relative to the average stock |
|---|---|
| every fifth of the market by score, weakest to strongest | within ±0.05 points of the average, standard errors 0.01–0.03 |
| the top 5 of the whole market | −0.04 ± 0.13 points close to close |
| strongest fifth falling more than 4% the next day | 6.6% of cases, against 4.4% for the market: a more volatile list, not a better one |

Nothing tried on top of it rescued the one-day horizon: capping the run-up, an RSI ceiling, yesterday's volume and
where it closed in its range all landed inside the noise. Neither did looking at the open itself. For the 62 tracked
symbols (5,982 stock-sessions of minute data), the state at 09:45 (above the first 15 minutes' high and VWAP, inside the
range, or below it) left the rest of the day within ±0.06 points of the average whichever it was; among the strongest fifth of
the whole market, those that gapped up more than 2% did fade from the open to the close (−0.38 ± 0.14 points), but
waiting 30 minutes to look did not select better entries. Screened at 1, 5, 10 and 20 sessions, the inputs that point the right way are medium-term
momentum and closeness to the 120-day high at 10–20 sessions, at about one standard error with the same sign in both
halves of the year: not yet distinguishable from chance, and the horizon the CAN SLIM page already covers.

So the scorecard exists to settle the question with evidence as it accumulates, instead of with a story about the last
pick. The scripts that produced the numbers are in `scripts/research/` and open the database read-only
(`python3 -I scripts/research/market_backtest.py [path/to/stock-analyzer.db]`); rerun them as the history grows.

**Last data refresh** — a one-line label in the top-right corner of every page
except CAN SLIM, Wedge Pop, Setups and the Watchlist (each has its own *Last scan*) and Candles and Calls (whose
header carries **As of**, to the second), showing how long ago the page's
data was last written. It is a small stat panel without a title, so it takes one
row and sits beside or above the first panel. What it counts differs by page:

| Page | Newest of |
|---|---|
| Account Overview | last fill imported, last balance recorded, last trades reviewed |
| Stock Trend | the last CAN SLIM scan, which fetches the daily bars the stock's tiles and charts are drawn from each market evening; during the market day the newest candle is the previous session's |
| Company Details | last company page read from screener.in (any company; this one's is its *Read on* date), last live candle, last session ingested, since the ratios are restated at the latest price |

On Candles and Calls, **As of** much older than a few minutes during market hours
means the daemon is not running or cannot reach Groww.

**Help** — the whole explanation of every chart and table whose own description is too long for its tooltip. Hover
the ⓘ beside a panel's title for what it shows; Grafana's tooltip does not scroll (and its sanitizer drops the
`overflow` a description could ask for), so a description is kept to about twenty lines of it, at most 1,000
characters. A panel that needs more says the essentials there and ends with a link, *The whole explanation, on the
Help page*, which opens that panel's section of the Help page on its own. The page has a row for each page, a section
for each such panel, in the order of the pages. `PanelHelpTest` holds every description to the limit and every link
to a section.

One number to read carefully: the overview's charges are **all charges paid on
that day's fills**, while `pnl`'s charges are only those **allocated to lots that
closed**. Both are right; they answer different questions, and they differ
whenever a position is still open.

## Where the numbers come from

Every panel reads a view, not a hand-written join — `v_bet`, `v_daily_pnl`,
`v_equity_curve`, `v_daily_candles`, `v_weekly_candles`, `v_trade_markers`,
`v_reason_frequency`. They are created by schema migration v4 (see
`SchemaMigrator`), so the reporting logic lives in one place instead of being
retyped into a dozen panels, and `DashboardViewsTest` checks what each one
returns.

`GrafanaDashboardQueryTest` executes every query in every dashboard JSON against
a real migrated database on each build. A typo in dashboard SQL fails the build
rather than turning into an empty panel nobody investigates.

## Feeding the dashboards

```bash
# Overview needs trades, and a balance if you want a true account value
java -cp ../target/stock-analyzer.jar com.stockanalyzer.TradeJournalMain \
     trades import --broker --from 2026-08-01 --to 2026-08-28
java -cp ../target/stock-analyzer.jar com.stockanalyzer.TradeJournalMain \
     trades balance --cash 250000 --invested 50000

# Candles need sessions
java -cp ../target/stock-analyzer.jar com.stockanalyzer.DailyAnalysisMain \
     backfill --from 2026-06-01 --to 2026-08-28

# Reasons are attributed on import, and can be recomputed any time
java -cp ../target/stock-analyzer.jar com.stockanalyzer.TradeJournalMain \
     trades reasons --month 2026-08
```

Panels are not time-filtered in SQL — they return the full series and Grafana's
time range does the framing. If you accumulate years of one-minute history and a
panel gets slow, add `WHERE session_date >= date($__unixEpochFrom(), 'unixepoch')`
to that panel's query.
