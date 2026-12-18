package com.stockanalyzer.store;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** What the Market Watch page draws from; see {@code CanSlimMain marketwatch}. */
public interface MarketWatchRepository {

    /** The moving averages the market's breadth is counted against, in sessions. */
    List<Integer> BREADTH_AVERAGES = List.of(10, 20, 50, 200);

    /** Replaces an index's members, read from {@code source}, and puts the index at {@code position} in the page's order. */
    void replace(String index, int position, List<String> symbols, String exchange, String source, long nowEpoch);

    /** Puts an index at {@code position} in the page's order, keeping the members it holds. */
    void reorder(String index, int position);

    /** Drops the indices not named. Returns how many were dropped. */
    int retainOnly(Collection<String> indices);

    /** How many members each index holds, by index, in the page's order. */
    Map<String, Integer> counts();

    /**
     * The stocks whose bars the page needs: every member of an index, and every stock of the market with a bar in the
     * ten days to the latest session. Each once, members first, with the first and last session it has a bar for (null
     * when none) and how far back its bars have been asked for.
     */
    List<BarSpan> barSpans(String segment);

    /** Notes that a stock's bars have been asked for back to {@code from}. */
    void markAsked(long instrumentId, LocalDate from, long nowEpoch);

    /** The latest session any stock has a daily bar for. */
    Optional<LocalDate> latestSession();

    /**
     * Works out the market's breadth again for every session from the daily bars: for each of {@link #BREADTH_AVERAGES},
     * how many stocks closed above and below their average of that many sessions (their own sessions, today's close
     * included), out of those with that many sessions of bars. Returns the sessions written.
     */
    int rebuildBreadth(String segment, long nowEpoch);

    /**
     * Works out the whole market again for every session from the daily bars, a row a session for the Market Watch
     * charts to read rather than every stock's bars: how many stocks closed above, below and at their own previous close
     * (out of those with one), how many 2% and 5% or more above and below it, and how many made a new 52-week high and
     * low (out of those with a year of bars: a day's high above every high of the 364 days before it, its low below
     * every low). Returns the sessions written.
     */
    int rebuildSessions(String segment, long nowEpoch);

    /**
     * Works out the new highs and lows again over each of the stored windows ({@code NewHighsLows.WINDOW_MONTHS}), for
     * every session, for the whole market and each index's members (a stock in two indices counted in each), and the
     * stocks that made one on the latest session. Returns the rows written for the sessions.
     */
    int rebuildHighsLows(String segment, long nowEpoch);

    /**
     * Each stock's close on the market's last session before {@code session} (the latest day any stock has a daily bar
     * for, before it), by exchange and symbol joined by an underscore ({@code NSE_RELIANCE}). A stock with no bar that
     * day is left out.
     */
    Map<String, Double> previousCloses(String segment, LocalDate session);

    /** Stores a reading of the market's advances and declines, replacing one held for the same minute. */
    void saveLiveBreadth(LiveBreadth reading, long nowEpoch);

    /**
     * Keeps each stock's price at a minute of the session under way, replacing the price it had; a stock not priced
     * keeps its last one, and the prices of an earlier session are dropped.
     */
    void saveLivePrices(LocalDate session, long tsEpoch, List<LivePrice> prices);

    /**
     * Stores each index's reading at the minute {@code tsEpoch}: its members among the prices kept for that minute
     * ({@link #saveLivePrices}), counted as the whole market's reading counts them.
     */
    void saveIndexLiveBreadth(LocalDate session, long tsEpoch, long nowEpoch);

    /** Drops the readings of all but the latest {@code keepSessions} sessions (zero: all). Returns how many were dropped. */
    int pruneLiveBreadth(int keepSessions);

    /** Writes an index's own daily bars, replacing those held for the same sessions. */
    void upsertIndexBars(String index, List<IndexBar> bars, long nowEpoch);

    /**
     * @param member    in one of the indices followed
     * @param askedFrom how far back its bars have been asked for, or null
     */
    record BarSpan(String symbol, String exchange, boolean member, LocalDate first, LocalDate last, LocalDate askedFrom) {
    }

    /**
     * The whole market against the previous session's close at one minute of a session.
     *
     * @param tsEpoch the minute of the reading
     * @param counted the stocks priced, {@code above + below + unchanged}
     * @param asked   the stocks asked for: those with a close on the previous session
     * @param upBy2   of the stocks above, those 2% or more above (a stock exactly 2% up among them)
     * @param downBy2 of the stocks below, those 2% or more below
     * @param upBy5   of the stocks above, those 5% or more above
     * @param downBy5 of the stocks below, those 5% or more below
     */
    record LiveBreadth(LocalDate session, long tsEpoch, int above, int below, int unchanged, int counted, int asked,
                       int upBy2, int downBy2, int upBy5, int downBy5) {
    }

    /** A stock's last price in the session under way, beside its close on the previous session. */
    record LivePrice(String exchange, String symbol, double price, double previousClose) {
    }

    /** One session of an index, with its 14-day RSI (null until there are 14 changes to average). */
    record IndexBar(LocalDate date, long tsEpoch, double open, double high, double low, double close, Double rsi14) {
    }
}
