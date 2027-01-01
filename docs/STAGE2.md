# Stage 2

The Stage 2 page lists the stocks in a strong, orderly uptrend, and shows which of them have pulled back to one of
their moving averages. That pullback is the buy point.

`Stage2Main scan` reads only the daily bars the database already holds. It needs no broker and no website, and takes a
few seconds. `evening.sh` runs it right after the Wedge Pop scan (step 9b).

These are readings of a rule against the data, not recommendations.

## Which stocks are read

The same stocks the Wedge Pop scan reads: every stock with daily bars that the CAN SLIM market scan would rank.

- At least `canslim.market.min.sessions` sessions of history.
- A last close of at least `min.price`.
- An average daily value traded of at least `min.turnover` over 50 sessions.
- A last bar no more than `max.stale.days` before the session read.

Each one also needs both MDTs (below), which takes 147 sessions of bars.

## In Stage 2

A stock is in Stage 2 on a session when both of these hold:

1. **Momentum.** It is among the `stage2.top` (200) highest **MDT** of the stocks read, and among the 200 highest
   **MDT30**.
   - MDT is the close over the average close of the six months (126 sessions) up to it.
   - MDT30 is the same ratio 21 sessions earlier.
   - These are the MDT columns of the Setups page. Stocks level on a value share the better rank.
2. **Trend.** Its close is at or above the 10-day EMA, the 10-day at or above the 20-day, and the 20-day above the
   50-day.

The daily bars are not adjusted for splits and bonuses. When a close in the six months is under 0.65 or over 1.5 times
the one before, the stock has no MDT, so it is not ranked. That keeps a split from reading as a crash or a rally.

The EMAs start from the first close and run over every bar. This is how the Wedge Pop scan, the `stock_ema` table and
the charts work them out, so the lines drawn are the ones the scan read.

## The buy point: a pullback to an EMA

A Stage 2 stock closes at or above its 10-day EMA, so a pullback is read from the day's low. Each Stage 2 stock gets
the first of these that applies:

| Reading | Rule | Pivot |
|---|---|---|
| Pullback to EMA 50 | the low at most `stage2.touch.pct` (1%) above the 50-day EMA, or under it | the 50-day EMA |
| Pullback to EMA 20 | the same for the 20-day EMA | the 20-day EMA |
| Pullback to EMA 10 | the same for the 10-day EMA | the 10-day EMA |
| Near EMA 10 | no EMA reached; the close at most `stage2.near.pct` (3%) above the 10-day EMA | the 10-day EMA |
| Extended | further above the 10-day EMA | the 10-day EMA |

When the low reached more than one EMA, the deepest one counts. The pivot is the level a pullback came to, or the next
one it would come to.

How often this fires: a stock riding its 10-day EMA can touch it many sessions in a row. Over the first 120 sessions
read, about 55% of Stage 2 readings had the low within 1% of the 10-day EMA or lower. About 37% reached it outright.
Lower `stage2.touch.pct` (0 means the low must reach the EMA) to make the list stricter.

## What is stored

- Each session read is a run: a row in `stage2_run`, keyed by the session. Reading a session again replaces its run.
- That session's Stage 2 stocks go in `stage2_stock`, with their measures, ranks, reading and pivot.
- The latest session's stocks are `v_stage2_latest`.
- `stage2.keep.runs` (250, about a year) sessions are kept. The charts mark past pullbacks from them, and the page
  counts how many sessions in a row a stock has been in Stage 2.

`Stage2Main scan --backfill N` also reads the N sessions before the latest that are not stored yet:

- The first run can fill the year at once (`--backfill 250`).
- The evening job passes `--backfill 5`, so one missed evening leaves no gap.

## Where it shows

- **The Stage 2 page.**
  - A **Sector** box at the top, as on CAN SLIM, narrowing the counts, the lists and the symbols to pick from.
  - The counts across the top.
  - The pullbacks with their pivot.
  - The rest of Stage 2, near the 10-day EMA first.
  - The Setups chart, with a pink dot at the low of each pullback (and, as on Setups, the bases, wedges and pivots).
  - Each stock's sessions in Stage 2.
- **Setups.** The setups table lists every Stage 2 stock, with its reading and pivot. A pullback ranks with the buy
  ranges, first. The RS table has its reading.
- **The Watchlist.** Both lists have its reading, and the watchlist has the close against its pivot.
- **The charts** of Setups and the Watchlist can draw the same dots: **Stage 2 pullbacks** in **Show on the chart**.
