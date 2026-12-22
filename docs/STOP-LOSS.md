# Stop losses for held shares

Each evening, after the close, `StopLossMain suggest` works out a stop for every stock every account holds. The stop
is the price to sell at in the next session, and the output says what it rests on. `evening.sh` runs it last, once the
CAN SLIM scan has stored the day's bars. It prints the stops to the evening log (`logs/evening/evening-YYYY-MM-DD.log`)
and sends one notification per holding through the alert channels (`alerts.sinks`; on a Mac a desktop banner).

It suggests stops. It places no orders and sets no GTT triggers.

## What is held

The holdings are what `v_held_now` says: Groww's latest holdings reading for each account, plus the fills since. The
average cost is Groww's figure, with any delivery bought since averaged in. The stop is worked out from the stock's
daily bars up to and including the session (the `--date`, today by default). If the latest bar held is older than a
trading session, the output says the stop is from that older session.

## The supports

These are the levels under the close that a stop can rest on:

| Basis | What it is |
|---|---|
| 10-day EMA | The exponential moving average of 10 closes: the short-term trend a strong stock rides over. |
| 20-day EMA | The 20-close EMA: the medium-term trend. |
| Rising trend line | A line through two swing lows of the last 60 sessions, the later one higher, that no close since the first has fallen under. It is carried forward to the next session. A swing low is lower than the two sessions on each side of it. |
| Key candle's low | The low of the heaviest-volume up day (a close over the one before) of the last 10 sessions, if it traded at least 1.5 times the average volume of the 50 sessions before it: where buyers came in. |
| Swing low | The lowest low of the last 10 sessions. |
| Last candle's low | The low of the session just ended. |
| 50-day average | The simple average of 50 closes: the line an uptrend is defended at. |

The EMAs start from the first bar's close and run over every bar held, as the charts work them out. A level at or over
the close is resistance, not support, and is left out.

## Choosing the stop

1. **A day's swing** is the average true range (ATR) over 14 sessions. The true range is the high minus the low,
   stretched to include any gap from the previous close.
2. **Each support's stop** sits a quarter of an ATR under the support, so a touch of the level does not set it off.
   Stops are rounded down to the tick (₹0.05).
3. **Too close:** a stop within one ATR of the close is noise, because a normal day would set it off.
4. **Too far:** a stop more than 8% under the close risks too much.
5. **The stop:** of the supports left, the highest stop wins, because it gives back the least.
6. **The loss cap:** if no support is left, the stop is 8% under the close.

## Shares in profit

When the close is over the average cost, the stop keeps the gain where it can:

- **Average cost:** the stop is raised to at least the average cost, so a gain is not turned into a loss.
- **Half the gain:** from a 5% gain, the stop is raised to keep half the gain over the cost.

Each floor applies only if it is at least one ATR under the close. A gain smaller than a normal day's swing cannot be
kept without a normal day selling the shares. In that case the chart's stop stands, and the reason says it gives the
gain back. A floor replaces the chart's stop only when it is higher, so a stock trending well over its cost keeps its
trailing stop.

## What it says

Each holding gets these figures:

- the stop and its basis;
- how far the stop is under the close;
- what the stop would make or lose against the average cost;
- the rupees between the close and the stop for the shares held;
- the reason, in words. For example: "the 10-day EMA at 412.30, the short-term trend the stock rides over; the stop
  sits a quarter of a day's swing (ATR 9.80) under it".

The log also lists every support with its stop, and why any support was passed over.

The notifications are keyed by account, stock, next session and stop. Running the evening again sends nothing twice,
and a stop that has changed is sent again. A holding with no daily bars gets a notification that says so.

## The GTT to set

The evening also keeps each stop, in `stop_suggestion`, with the GTT trigger and limit price to set for it. The
Watchlist page sets them beside each account's own stop-loss GTT, read from Groww (`StopLossMain gtts`, every 15
minutes through the day and in the evening run), and says what to change in the Groww app.

- **The trigger** is the stop moved to a round price: the nearest multiple of ₹5 when that is within
  `gtt.round.pct` (0.5%) of the stop, else the nearest whole rupee when that is, else the stop itself. A stop of 812.35
  gives 810; 102.70 gives 103.
- **The limit**, the sell order's price once the trigger fires, is `gtt.limit.pct` (0.5%) under the trigger, rounded
  down: 805.95 for 810. A gap down that opens under the limit leaves the order unfilled.
- Both are put on a price step NSE accepts: the coarser of its old rule (₹0.05 at every price) and its price-banded one
  (₹0.10 from ₹1,000, ₹0.50 from ₹5,000, ₹1 from ₹10,000, ₹5 from ₹20,000).

Nothing is set at Groww from here. Its API sets or changes a GTT only from a registered static IP; the reading
needs none.

## Settings

The settings are under `stoploss.*` in `application.properties`. The tick is `alerts.sell.tick.size`.

| Key | Default | Meaning |
|---|---|---|
| `swing.sessions` | 10 | sessions the swing low is the lowest of |
| `key.candle.sessions` | 10 | sessions the key candle is looked for in |
| `key.candle.volume.ratio` | 1.5 | times the 50-day average volume the key candle must trade |
| `trend.sessions` | 60 | sessions a trend line's swing lows are looked for in |
| `pivot.strength` | 2 | sessions on each side a swing low is lower than |
| `atr.sessions` | 14 | sessions of the average true range |
| `buffer.atr` | 0.25 | ATRs a stop sits under its support |
| `min.gap.atr` | 1 | ATRs a stop must be under the close |
| `max.risk.pct` | 8 | furthest a stop may be under the close, and the loss cap |
| `lock.from.pct` | 5 | gain from which half of it is kept |
| `lock.share.pct` | 50 | share of the gain kept |
| `gtt.round.pct` | 0.5 | how far from the stop a round trigger may be |
| `gtt.limit.pct` | 0.5 | how far under the trigger the GTT's limit is |
