# Wedge Pop

Oliver Kell's Wedge Pop, which he calls "The Money Pattern": the bottom that starts a new uptrend, as TraderLion
describes it in *Wedge Pop: The Money Pattern*. The Wedge Pop page lists the stocks that have just popped, the ones
near a pivot, the ones in the buy range and the ones with a sell signal, and charts each with its expected top.

`WedgePopMain scan` reads the pattern from the daily bars the database already holds. The CAN SLIM scan stores more
than a year of them for every listed equity each evening, so the Wedge Pop scan needs no broker and no website, and
takes a few seconds. `evening.sh` runs it last, after the CAN SLIM scan and Market Watch.

These are readings of a published description against the data, not recommendations.

## Which stocks

Every stock with daily bars that the CAN SLIM market scan would rank:

- at least `canslim.market.min.sessions` (126) sessions of history;
- a last close of at least `min.price` (₹10);
- an average daily value traded of at least `min.turnover` (₹1 crore) over 50 sessions;
- a last bar no more than `max.stale.days` (10) before the newest held.

A wedge in a stock that changes hands a few times a day is noise. During the session, today's half-formed bar is not
read: its volume would never pass for a pop.

## The stages

The description names the parts of the pattern but gives no numbers. Each rule below says what it stands for. The
numbers are this project's, set in `application.properties` under `wedgepop.*`.

The moving averages are the 10- and 20-day exponential moving averages (EMAs) of the close. They start from the
first close held and run over every bar, so the chart, which works them out the same way, draws the lines the scan
used.

1. **The drop.** "After a sharp rebound (the Reversal Extension), the stock consolidates beneath the moving averages."
   - The wedge's low is the lowest low of the last 30 sessions (`low.window`).
   - That low must be at least 15% (`min.decline.pct`) under the highest high of the 60 sessions before it
     (`prior.window`).
   - On the day of the low, the stock must close under the 20-day EMA.
2. **The wedge.** "During a selloff, moving averages like the 10-day and 20-day widen as the price falls. When the
   stock consolidates, these averages start to tighten." The pivot "forms as the price fluctuates between the lows
   and the moving averages, retesting both levels." So, at the end of the wedge:
   - at least two sessions have passed since the low (`min.retreat`): "rallies to test the moving averages and has
     a few days to retreat";
   - the two EMAs are within 3% of each other (`max.ema.spread.pct`), and their gap is at most 0.6 times
     (`spread.shrink`) their widest in the ten sessions up to the low;
   - the **pivot**, the highest high since the low, stands no more than 5% above the higher EMA
     (`pivot.over.ema.pct`): it formed against the averages, not above them;
   - the wedge from its low to its pivot is no more than 25% deep (`max.depth.pct`);
   - volume has dried up: the average daily volume from the day after the low to the wedge's last day is no more
     than the average of the 50 sessions before the low (`dry.up.volume.ratio`, 1.0). The description mentions volume
     only for the pop; a quiet consolidation before a loud pop is how chart readers usually see it, and the
     near-pivot reason says how quiet (for example "on 0.62x the volume before the low"). A wedge that stops being
     quiet stops being a wedge, so a pop out of it is not counted either.
3. **The pop.** "Enter on a strong price bar with increased volume when the stock breaks through the pivot." It is
   the first close that is all of these:
   - above the pivot and above both EMAs;
   - on at least 1.4 times the 50-day average volume (`pop.volume.ratio`; the same as a CAN SLIM breakout);
   - in the upper half of the day's range (`pop.close.position`).

   A pop that opened above the day before's high is marked **Gap up**: "Most Wedge Pops that lead to new, powerful
   trends start with gaps."
4. **After it.** The first of these ends the pop, and a new wedge can form after it:
   - **The pop failed:** a close under the pop day's low. "If the price breaks down, be quick to cut any losses."
     The pop day's low is the **stop**.
   - **Wedge drop:** a close under both EMAs. This is the pattern's mirror, the trend the pop began has broken.
   - **Reached the expected top:** the price trades up to it.

## The expected top

The description gives no target. The page's **expected top** is the high the decline began from: the highest high of
the 60 sessions before the wedge's low. A falling wedge is classically expected to retrace the whole decline that
formed it. Reaching that high is the point the move back up has made good its drop. It is the end of the cycle the
pop began, and a place to take profits or tighten the stop.

## What the page shows

| Signal | When |
|---|---|
| Buy: in the buy range | popped in the last 10 sessions (`recent.pop.sessions`), no sell signal since, and closing between the pivot and 5% above it (`buy.range.pct`) |
| Near the pivot | in a wedge, closing within 5% under its pivot (`near.pivot.pct`) |
| Pullback: in the wedge | still a wedge, but the close has pulled back more than 5% under the pivot (`near.pivot.pct`): no pop is near until it climbs back, and within 5% it is near the pivot again |
| Popped, past the buy range | popped, no sell signal since, but more than 5% above the pivot, back under it, or more than 10 sessions ago |
| Sell: the pop failed / wedge drop / reached the expected top | a pop ended in the last 5 sessions (`recent.sell.sessions`) |
| Popped, already ended | popped in the last 10 sessions, and a sell signal more than 5 sessions ago ended it |

The tiles count the stocks, left to right:

- near the pivot;
- pulled back in a wedge;
- in the buy range;
- popped in the last 10 sessions, whatever has happened since;
- with a sell signal in the last 5 sessions.

Under them, three lists share one row in the same order: the buy range, near-pivot and pulled-back stocks, the recent pops, and
the sell signals. The first lists the pullbacks last.

The Sector box narrows the tiles and lists, as on CAN SLIM.

The chart shows the stock's daily candles, each day's volume along its bottom, and both EMAs, with these marks:

- each wedge as a yellow box from its low to the day before the pop, with the pivot on top;
- the pop;
- the stop and the expected top while the pop lasts;
- a mark for each sell signal.

A wedge still forming near its pivot is drawn up to the latest bar, with its expected top ahead of it.

The volume bars along the chart's bottom are colored exactly as on CAN SLIM (the same SQL, checked by a test): red or
green against the previous close, light blue and yellow for the heaviest and lightest of 20 sessions, white for a bull
snort, Q and Y dots for the highest or lowest of 3 and 12 months, and a magenta glow for over a million shares on a 5%
rise. Hovering a day gives that color in words, the volume as a multiple of the 50-day average, the average, and the
volume a close through the pivot needs.

Under the chart, on the same dates, is CAN SLIM's quarterly results and announcements chart: revenue and net profit on
the day the results came out, and the announcements gathered into shaded windows. Buttons under them open the stock on
Stock Trend, Company Details and Announcements, and the table under those lists every pop found in the bars held and
how each ended.

## Storage

- `wedge_pop_run`: a row per scan.
- `wedge_pop_signal`: each scan's stocks with something to show (the newest `keep.runs`, 30, kept).
  `v_wedge_pop_latest` is the latest scan's.
- `wedge_pop`: every pop found in the bars held, replaced by each scan.
