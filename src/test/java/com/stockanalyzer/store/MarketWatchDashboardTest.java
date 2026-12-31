package com.stockanalyzer.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.stockanalyzer.canslim.CompanyProfile;
import com.stockanalyzer.canslim.DailyBar;
import com.stockanalyzer.store.jdbc.SqliteCompanyProfileRepository;
import com.stockanalyzer.store.jdbc.SqliteDailyBarRepository;
import com.stockanalyzer.store.jdbc.SqliteMarketWatchRepository;
import com.stockanalyzer.store.jdbc.SqliteInstrumentRepository;
import com.stockanalyzer.util.JsonMapper;
import com.stockanalyzer.util.MarketClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.Random;
import java.util.TreeMap;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Market Watch, by running its own queries over daily bars and index members stored the way the CAN SLIM scan and
 * {@code CanSlimMain marketwatch} store them. The prices are invented.
 */
class MarketWatchDashboardTest {

    private static final Path DASHBOARDS = Path.of("grafana", "dashboards");
    private static final MarketClock CLOCK = MarketClock.nse();
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @TempDir
    Path directory;

    private Database database;
    private SqliteInstrumentRepository instruments;
    private SqliteDailyBarRepository dailyBars;
    private SqliteMarketWatchRepository members;

    @BeforeEach
    void setUp() {
        database = TestDatabase.open(directory);
        instruments = new SqliteInstrumentRepository(database);
        dailyBars = new SqliteDailyBarRepository(database);
        members = new SqliteMarketWatchRepository(database);
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    /** Weekdays from {@code start}, {@code count} of them. */
    private static List<LocalDate> sessions(LocalDate start, int count) {
        List<LocalDate> days = new ArrayList<>();
        for (LocalDate day = start; days.size() < count; day = day.plusDays(1)) {
            if (day.getDayOfWeek() != DayOfWeek.SATURDAY && day.getDayOfWeek() != DayOfWeek.SUNDAY) {
                days.add(day);
            }
        }
        return days;
    }

    private void store(String symbol, List<DailyBar> bars) {
        long id = instruments.findOrCreate(symbol, "NSE", "CASH");
        dailyBars.upsert(id, bars, bar -> CLOCK.sessionOpenEpoch(bar.date()));
    }

    /**
     * Where the daily charts draw a session: from the start of its own day, so nothing of it reaches into the next day
     * (drawn from 09:15, the last session's bar ran past midnight and read as today's).
     */
    private static long dayStart(LocalDate day) {
        return day.atStartOfDay(IST).toEpochSecond();
    }

    /** The session a daily chart's time stands for. */
    private static LocalDate dayOf(Object time) {
        return Instant.ofEpochSecond(((Number) time).longValue()).atZone(IST).toLocalDate();
    }

    private static DailyBar bar(LocalDate day, double high, double low) {
        return new DailyBar(day, (high + low) / 2, high, low, (high + low) / 2, 1000);
    }

    private static JsonNode dashboard(String file) throws IOException {
        return JsonMapper.INSTANCE.readTree(Files.readString(DASHBOARDS.resolve(file)));
    }

    private static String sql(int panel, String indices, LocalDate from) throws IOException {
        return sql(panel, indices, from, "'Whole Market'");
    }

    /** The panel's query with {@code scope} (quoted) as the index the market charts count, over a 364-day range. */
    private static String sql(int panel, String indices, LocalDate from, String scope) throws IOException {
        return sql(panel, indices, from, scope, 364);
    }

    /**
     * The panel's query over a time range of {@code rangeDays} from {@code from}: the window new highs and lows are
     * measured over.
     */
    private static String sql(int panel, String indices, LocalDate from, String scope, int rangeDays) throws IOException {
        JsonNode found = StreamSupport.stream(dashboard("10-market-watch.json").path("panels").spliterator(), false)
                .filter(p -> p.path("id").asInt() == panel).findFirst().orElseThrow();
        String text = found.path("targets").get(0).path("rawQueryText").asText()
                .replace("${index:sqlstring}", indices)
                .replace("${scope:sqlstring}", scope)
                .replace("$__from/1000", String.valueOf(CLOCK.sessionOpenEpoch(from)))
                .replace("$__to/1000", String.valueOf(CLOCK.sessionOpenEpoch(from.plusDays(rangeDays))));
        assertTrue(!text.contains("$"), "an unfilled variable would make this prove nothing: " + text);
        return text;
    }

    /** What Market Watch's evening step does after reading the bars: the whole market a session, for the charts. */
    private void counted() {
        members.rebuildSessions("CASH", 1_795_000_000L);
    }

    private List<Map<String, Object>> rows(String sql) {
        return database.read(connection -> {
            List<Map<String, Object>> rows = new ArrayList<>();
            try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
                ResultSetMetaData meta = rs.getMetaData();
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int i = 1; i <= meta.getColumnCount(); i++) {
                        row.put(meta.getColumnLabel(i), rs.getObject(i));
                    }
                    rows.add(row);
                }
            }
            return rows;
        });
    }

    /** The day as drawn: its bias background if it has one, and its net new highs, the one bar series. */
    private static String drawn(Map<String, Object> row) {
        int net = ((Number) row.get("Net new highs")).intValue();
        boolean positive = ((Number) row.get("Positive bias")).intValue() == 1;
        boolean negative = ((Number) row.get("Negative bias")).intValue() == 1;
        assertTrue(!(positive && negative), "one background a day");
        return (positive ? "Positive bias " : negative ? "Negative bias " : "") + net;
    }

    private static Integer intOrNull(Object value) {
        return value == null ? null : ((Number) value).intValue();
    }

    /**
     * One member with a flat year (high 101, low 99) and then a script: four new highs, a day that only equals the
     * high, three new lows, a new high. Beside it, a member listed too recently to count, rising every day, and, when
     * asked for, a stock outside the index with a year behind it, rising too: a new high every session, which the
     * whole market counts and the index does not.
     */
    private List<LocalDate> scripted(boolean outsideTheIndex) {
        List<LocalDate> days = sessions(LocalDate.of(2025, 6, 2), 280 + 9);
        List<DailyBar> one = new ArrayList<>();
        for (int i = 0; i < 280; i++) {
            one.add(bar(days.get(i), 101, 99));
        }
        double[][] script = {{102, 100}, {103, 100}, {104, 100}, {105, 100}, {105, 100}, {100, 98}, {100, 97},
                {100, 96}, {106, 100}};
        for (int i = 0; i < script.length; i++) {
            one.add(bar(days.get(280 + i), script[i][0], script[i][1]));
        }
        store("ONE", one);
        List<DailyBar> rising = new ArrayList<>();
        List<DailyBar> outside = new ArrayList<>();
        for (int i = 200; i < days.size(); i++) {
            rising.add(bar(days.get(i), 100 + i, 90 + i));
        }
        for (int i = 0; i < days.size(); i++) {
            outside.add(bar(days.get(i), 100 + i, 90 + i));
        }
        store("NEWLY", rising);
        if (outsideTheIndex) {
            store("OUTSIDE", outside);
        }
        members.replace("NIFTY TEST", 0, List.of("ONE", "NEWLY"), "NSE", "test", 1_795_000_000L);
        return days;
    }

    @Test
    @DisplayName("net new highs a session; a bias from the third session in a row on one side; an even day ends a run")
    void netNewHighsAndBias() throws IOException {
        List<LocalDate> days = scripted(false);
        counted();

        List<Map<String, Object>> rows = rows(sql(3, "", days.get(270)));
        List<Map<String, Object>> last = rows.subList(rows.size() - 9, rows.size());

        assertEquals(List.of("1", "1", "Positive bias 1", "Positive bias 1", "0", "-1", "-1", "Negative bias -1", "1"),
                last.stream().map(MarketWatchDashboardTest::drawn).toList(),
                "a high that only equals the year's best is not a new one");
        assertEquals(dayStart(days.get(280)), ((Number) last.getFirst().get("time")).longValue());
        assertEquals(List.of(1, 1, 1, 1, 0, -1, -1, -1, 1), last.stream()
                .map(row -> ((Number) row.get("Net new highs")).intValue()).toList());
        assertEquals(100.0, ((Number) last.getLast().get("Net new highs, % of stocks counted")).doubleValue());
        assertEquals(0.2, ((Number) last.getLast().get("10-day average")).doubleValue(),
                "the last 10 sessions: 0, four up, 0, three down, one up");
        assertTrue(rows.stream().allMatch(row -> ((Number) row.get("Stocks counted")).intValue() == 1),
                "the stock listed within the year is not counted");
        LocalDate firstCounted = dayOf(rows.getFirst().get("time"));
        assertTrue(!firstCounted.isBefore(days.getFirst().plusDays(364)), "no day without a year behind it");
    }

    @Test
    @DisplayName("the chart counts the whole market: a stock in no index counts as well")
    void wholeMarket() throws IOException {
        List<LocalDate> days = scripted(true);
        counted();

        List<Map<String, Object>> rows = rows(sql(3, "", days.get(270)));
        List<Map<String, Object>> last = rows.subList(rows.size() - 9, rows.size());

        assertEquals(List.of(2, 2, 2, 2, 1, 0, 0, 0, 2), last.stream()
                .map(row -> ((Number) row.get("Net new highs")).intValue()).toList(),
                "OUTSIDE's new high every session on top of ONE's script");
        assertEquals(2, ((Number) last.getLast().get("Stocks counted")).intValue(),
                "ONE and OUTSIDE; NEWLY has no year behind it");
        assertEquals(List.of("Positive bias 2", "Positive bias 2", "Positive bias 2", "Positive bias 2",
                        "Positive bias 1", "0", "0", "0", "2"),
                last.stream().map(MarketWatchDashboardTest::drawn).toList(),
                "OUTSIDE alone kept the market above zero for weeks; ONE's three new lows even it out, ending the run");
    }

    @Test
    @DisplayName("the window is the time range picked: Last 3 months measures each day against the 3 months before it")
    void windowIsTheRangePicked() throws IOException {
        List<LocalDate> days = sessions(LocalDate.of(2025, 6, 2), 300);
        LocalDate last = days.getLast();
        // OLD peaked at 120 some nine months back and has drifted at 100 since; its last high, 110, beats the last three
        // months but not the year. YOUNG was listed about four months ago and rises every day.
        List<DailyBar> old = new ArrayList<>();
        List<DailyBar> young = new ArrayList<>();
        for (int i = 0; i < days.size(); i++) {
            double high = i == 100 ? 120 : i == days.size() - 1 ? 110 : 101;
            old.add(bar(days.get(i), high, 99));
            if (i >= days.size() - 85) {
                young.add(bar(days.get(i), 50 + i, 40 + i));
            }
        }
        store("OLD", old);
        store("YOUNG", young);
        members.replace("NIFTY TEST", 0, List.of("OLD"), "NSE", "test", 1);
        counted();

        LocalDate quarterFrom = last.minusDays(91);
        Map<String, Object> quarter = rows(sql(3, "", quarterFrom, "'Whole Market'", 91)).getLast();
        assertEquals(Arrays.asList(2, 0, 2), Arrays.asList(intOrNull(quarter.get("New highs")),
                intOrNull(quarter.get("New lows")), intOrNull(quarter.get("Stocks counted"))),
                "OLD above its last three months; YOUNG has three months behind it, so it counts, and rises");
        Map<String, Object> year = rows(sql(3, "", last.minusDays(364))).getLast();
        assertEquals(Arrays.asList(0, 0, 1), Arrays.asList(intOrNull(year.get("New highs")),
                intOrNull(year.get("New lows")), intOrNull(year.get("Stocks counted"))),
                "OLD under its year's 120; YOUNG has no year behind it");

        Map<String, Object> index = rows(sql(3, "", quarterFrom, "'NIFTY TEST'", 91)).getLast();
        assertEquals(Arrays.asList(1, 1), Arrays.asList(intOrNull(index.get("New highs")),
                intOrNull(index.get("Stocks counted"))), "the index ticked: OLD alone");

        List<Map<String, Object>> table = rows(sql(2, "'NIFTY TEST'", quarterFrom, "'Whole Market'", 91));
        assertEquals(List.of(Arrays.asList("Whole Market", 2, 2), Arrays.asList("NIFTY TEST", 1, 1)),
                table.stream().map(row -> Arrays.asList(row.get("Index"), intOrNull(row.get("New highs")),
                        intOrNull(row.get("Members counted")))).toList(), "the table measures over the same range");
        assertEquals(List.of(0, 0), rows(sql(2, "'NIFTY TEST'", last.minusDays(364))).stream()
                .map(row -> intOrNull(row.get("New highs"))).toList());

        List<Map<String, Object>> list = rows(sql(4, "'NIFTY TEST'", quarterFrom, "'Whole Market'", 91));
        assertEquals(List.of(Arrays.asList("OLD", 110.0, 101.0), Arrays.asList("YOUNG", (double) (50 + days.size() - 1),
                        (double) (50 + days.size() - 2))),
                list.stream().map(row -> Arrays.asList(row.get("Symbol"), row.get("Day's high"), row.get("Previous high")))
                        .toList(), "the previous high is the three months' best");
        assertEquals(List.of(), rows(sql(4, "'NIFTY TEST'", last.minusDays(364))), "against the year, neither");
    }

    @Test
    @DisplayName("Last 3 months, 6 months and 1 year read the evening's stored counts; any other range works them out")
    void storedWindowsAreRead() throws IOException {
        List<LocalDate> days = sessions(LocalDate.of(2025, 6, 2), 300);
        LocalDate last = days.getLast();
        List<DailyBar> old = new ArrayList<>();
        List<DailyBar> young = new ArrayList<>();
        for (int i = 0; i < days.size(); i++) {
            old.add(bar(days.get(i), i == 100 ? 120 : i == days.size() - 1 ? 110 : 101, 99));
            if (i >= days.size() - 85) {
                young.add(bar(days.get(i), 50 + i, 40 + i));
            }
        }
        store("OLD", old);
        store("YOUNG", young);
        members.replace("NIFTY TEST", 0, List.of("OLD"), "NSE", "test", 1);
        counted();
        LocalDate from = last.minusDays(91);
        Function<String, List<Integer>> chart = scope -> {
            try {
                Map<String, Object> row = rows(sql(3, "", from, scope, 91)).getLast();
                return List.of(intOrNull(row.get("New highs")), intOrNull(row.get("New lows")),
                        intOrNull(row.get("Stocks counted")));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        };
        List<Integer> worked = chart.apply("'Whole Market'");

        assertTrue(members.rebuildHighsLows("CASH", 1_795_000_000L) > 0);
        assertEquals(worked, chart.apply("'Whole Market'"), "the stored counts are the ones worked out");
        assertEquals(List.of(2, 0, 2), worked);
        assertEquals(List.of(1, 0, 1), chart.apply("'NIFTY TEST'"));

        database.inTransaction(connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.execute("UPDATE high_low_session SET new_highs = new_highs + 40 WHERE months = 3");
            }
        });
        assertEquals(List.of(42, 0, 2), chart.apply("'Whole Market'"), "read from the stored rows");
        assertEquals(List.of(42, 41), rows(sql(2, "", from, "'Whole Market'", 91)).stream()
                .map(row -> intOrNull(row.get("New highs"))).toList(), "the table too, the index's as well");
        Map<String, Object> month = rows(sql(3, "", last.minusDays(30), "'Whole Market'", 30)).getLast();
        assertEquals(Arrays.asList(2, 0, 2), Arrays.asList(intOrNull(month.get("New highs")),
                intOrNull(month.get("New lows")), intOrNull(month.get("Stocks counted"))),
                "30 days is no stored window: worked out from the bars");

        List<Map<String, Object>> list = rows(sql(4, "", from, "'Whole Market'", 91));
        assertEquals(List.of(Arrays.asList("OLD", "High", 110.0, 101.0), Arrays.asList("YOUNG", "High",
                        (double) (50 + days.size() - 1), (double) (50 + days.size() - 2))),
                list.stream().map(row -> Arrays.asList(row.get("Symbol"), row.get("New"), row.get("Day's high"),
                        row.get("Previous high"))).toList(), "the list from the stored stocks");
        database.inTransaction(connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.execute("DELETE FROM high_low_stock WHERE months = 3");
            }
        });
        assertEquals(List.of(), rows(sql(4, "", from, "'Whole Market'", 91)), "read from the stored rows");

        database.inTransaction(connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.execute("DELETE FROM high_low_session");
            }
        });
        assertEquals(List.of(2, 0, 2), chart.apply("'Whole Market'"), "nothing stored yet: worked out from the bars");
    }

    @Test
    @DisplayName("the stored counts match a brute-force count over calendar months, for the whole market and an index")
    void storedMatchABruteForceCount() {
        Random random = new Random(5);
        List<LocalDate> days = sessions(LocalDate.of(2024, 9, 2), 420);
        Map<String, List<DailyBar>> stocks = new TreeMap<>();
        for (int s = 0; s < 8; s++) {
            int listedAt = s < 6 ? 0 : 120 * (s - 5);
            double price = 100;
            List<DailyBar> bars = new ArrayList<>();
            for (int i = listedAt; i < days.size(); i++) {
                price *= 1 + (random.nextDouble() - 0.5) * 0.06;
                bars.add(bar(days.get(i), Math.round(price * 1.01 * 100) / 100.0, Math.round(price * 0.99 * 100) / 100.0));
            }
            stocks.put("R" + s, bars);
            store("R" + s, bars);
        }
        members.replace("NIFTY TEST", 0, List.of("R1", "R3", "R6"), "NSE", "test", 1);

        members.rebuildHighsLows("CASH", 1_795_000_000L);

        for (int months : List.of(3, 6, 12)) {
            for (String scope : List.of("Whole Market", "NIFTY TEST")) {
                List<String> expected = new ArrayList<>();
                for (LocalDate day : days) {
                    int highs = 0;
                    int lows = 0;
                    int counted = 0;
                    for (Map.Entry<String, List<DailyBar>> stock : stocks.entrySet()) {
                        if (scope.equals("NIFTY TEST") && !List.of("R1", "R3", "R6").contains(stock.getKey())) {
                            continue;
                        }
                        List<DailyBar> bars = stock.getValue();
                        LocalDate start = day.minusMonths(months);
                        DailyBar today = bars.stream().filter(b -> b.date().equals(day)).findFirst().orElse(null);
                        if (today == null || bars.getFirst().date().isAfter(start)) {
                            continue;
                        }
                        counted++;
                        List<DailyBar> window = bars.stream()
                                .filter(b -> !b.date().isBefore(start) && b.date().isBefore(day)).toList();
                        highs += today.high() > window.stream().mapToDouble(DailyBar::high).max().orElseThrow() ? 1 : 0;
                        lows += today.low() < window.stream().mapToDouble(DailyBar::low).min().orElseThrow() ? 1 : 0;
                    }
                    if (counted > 0) {
                        expected.add(day + " " + highs + " " + lows + " " + counted);
                    }
                }
                List<String> stored = rows("SELECT session_date || ' ' || new_highs || ' ' || new_lows || ' ' || counted "
                        + "AS line FROM high_low_session WHERE scope = '" + scope + "' AND months = " + months
                        + " ORDER BY session_date").stream().map(row -> row.get("line").toString()).toList();
                assertEquals(expected, stored, scope + " over " + months + " months");
                assertFalse(stored.isEmpty());
            }
        }
    }

    @Test
    @DisplayName("advances and declines: each session's stocks above and below their own previous close")
    void advancesAndDeclines() throws IOException {
        List<LocalDate> days = sessions(LocalDate.of(2026, 11, 2), 3);
        store("UP", List.of(bar(days.get(0), 100, 100), bar(days.get(1), 101, 101), bar(days.get(2), 102, 102)));
        store("DOWN", List.of(bar(days.get(0), 100, 100), bar(days.get(1), 99, 99), bar(days.get(2), 99, 99)));
        store("LISTED", List.of(bar(days.get(2), 50, 50)));
        members.replace("NIFTY TEST", 0, List.of("UP"), "NSE", "test", 1);
        counted();

        List<Map<String, Object>> rows = rows(sql(10, "", days.getFirst()));

        assertEquals(List.of(dayStart(days.get(1)), dayStart(days.get(2))),
                rows.stream().map(row -> ((Number) row.get("time")).longValue()).toList(),
                "the first session has no previous close to compare");
        assertEquals(List.of(Arrays.asList(1, 1, 0, 0, 50.0, 2), Arrays.asList(1, 0, 1, 1, 50.0, 2)),
                rows.stream().map(row -> Arrays.asList(intOrNull(row.get("Above the previous close")),
                        intOrNull(row.get("Below the previous close")), intOrNull(row.get("Net (above less below)")),
                        intOrNull(row.get("Unchanged")), ((Number) row.get("Above, % of stocks")).doubleValue(),
                        intOrNull(row.get("Stocks counted")))).toList(),
                "every stock held counts, in an index or not; one with a single bar has nothing to compare yet");
        JsonNode chart = StreamSupport.stream(dashboard("10-market-watch.json").path("panels").spliterator(), false)
                .filter(p -> p.path("id").asInt() == 10).findFirst().orElseThrow();
        assertEquals(List.of("Net (above less below)"), barSeries(chart), "the net is the bars; the counts on hover");
        assertEquals(List.of("red", "green"), signColours(chart, "Net (above less below)"),
                "red below zero, green from it");
    }

    @Test
    @DisplayName("an index ticked: the daily charts count its members only, the whole market otherwise")
    void anIndexTicked() throws IOException {
        List<LocalDate> days = sessions(LocalDate.of(2026, 11, 2), 12);
        List<DailyBar> up = new ArrayList<>();
        List<DailyBar> down = new ArrayList<>();
        for (int i = 0; i < days.size(); i++) {
            up.add(bar(days.get(i), 100 + i, 100 + i));
            down.add(bar(days.get(i), 100 - i, 100 - i));
        }
        store("UP", up);
        store("DOWN", down);
        members.replace("NIFTY TEST", 0, List.of("UP"), "NSE", "test", 1);
        counted();
        members.rebuildBreadth("CASH", 1);

        List<Map<String, Object>> index = rows(sql(10, "", days.getFirst(), "'NIFTY TEST'"));
        assertEquals(11, index.size());
        assertEquals(Arrays.asList(1, 0, 1, 100.0, 1), Arrays.asList(intOrNull(index.getLast().get("Above the previous close")),
                intOrNull(index.getLast().get("Below the previous close")), intOrNull(index.getLast().get("Net (above less below)")),
                ((Number) index.getLast().get("Above, % of stocks")).doubleValue(), intOrNull(index.getLast().get("Stocks counted"))),
                "UP alone, its member");
        Map<String, Object> market = rows(sql(10, "", days.getFirst())).getLast();
        assertEquals(Arrays.asList(1, 1, 2), Arrays.asList(intOrNull(market.get("Above the previous close")),
                intOrNull(market.get("Below the previous close")), intOrNull(market.get("Stocks counted"))));

        assertEquals(100.0, ((Number) rows(sql(8, "", days.getFirst(), "'NIFTY TEST'")).getLast().get("Above 10-day"))
                .doubleValue(), "UP over its 10-day average");
        assertEquals(50.0, ((Number) rows(sql(8, "", days.getFirst())).getLast().get("Above 10-day")).doubleValue(),
                "UP over, DOWN under");
        assertEquals(List.of(), rows(sql(10, "", days.getFirst(), "'NIFTY NONE'")), "an index with no members has no rows");
    }

    @Test
    @DisplayName("an index ticked: today's minutes count its members priced that minute, as the whole market's reading counts")
    void anIndexTickedToday() throws IOException {
        LocalDate day = LocalDate.of(2026, 12, 1);
        long first = CLOCK.epochOf(day, java.time.LocalTime.of(9, 15));
        long second = first + 60;
        members.replace("NIFTY TEST", 0, List.of("UP", "DOWN", "FLAT"), "NSE", "test", 1);
        reading(day, 9, 15, 2, 1, 1);
        reading(day, 9, 16, 1, 0, 0);
        members.saveLivePrices(day, first, List.of(new MarketWatchRepository.LivePrice("NSE", "UP", 102.0, 100.0),
                new MarketWatchRepository.LivePrice("NSE", "DOWN", 97.0, 100.0),
                new MarketWatchRepository.LivePrice("NSE", "FLAT", 100.0, 100.0),
                new MarketWatchRepository.LivePrice("NSE", "OTHER", 150.0, 100.0)));
        members.saveIndexLiveBreadth(day, first, 1);
        members.saveLivePrices(day, second, List.of(new MarketWatchRepository.LivePrice("NSE", "UP", 101.0, 100.0)));
        members.saveIndexLiveBreadth(day, second, 1);

        List<Map<String, Object>> rows = rows(sql(11, "", day, "'NIFTY TEST'"));

        assertEquals(List.of(first, second), rows.stream().map(row -> ((Number) row.get("time")).longValue()).toList());
        assertEquals(Arrays.asList(1, 1, 1, 1, 0, 3), Arrays.asList(intOrNull(rows.get(0).get("Above the previous close")),
                intOrNull(rows.get(0).get("Below the previous close")), intOrNull(rows.get(0).get("Up 2% or more")),
                intOrNull(rows.get(0).get("Down 2% or more")), intOrNull(rows.get(0).get("Down 5% or more")),
                intOrNull(rows.get(0).get("Stocks priced"))), "OTHER is no member; a 2% rise counts as 2%");
        assertEquals(1, intOrNull(rows.get(1).get("Stocks priced")), "only UP was priced at 9:16");
    }

    @Test
    @DisplayName("the latest session's table ticks the index the charts count, and a tick on it again goes back to the market")
    void chartColumn() throws IOException {
        List<LocalDate> days = scripted(true);
        counted();

        List<Map<String, Object>> rows = rows(sql(2, "'NIFTY TEST'", days.getFirst(), "'NIFTY TEST'"));

        assertEquals(List.of("Whole Market", "NIFTY TEST"), rows.stream().map(row -> row.get("Index")).toList());
        assertEquals(List.of("off", "on"), rows.stream().map(row -> row.get("Chart")).toList());
        assertEquals(List.of("Whole Market", "Whole Market"), rows.stream().map(row -> row.get("Pick")).toList(),
                "ticked: back to the whole market; the whole market's own tick picks it again");
        assertEquals(List.of("on", "off"), rows(sql(2, "'NIFTY TEST'", days.getFirst())).stream()
                .map(row -> row.get("Chart")).toList());
        assertEquals(List.of("Whole Market", "NIFTY TEST"), rows(sql(2, "'NIFTY TEST'", days.getFirst())).stream()
                .map(row -> row.get("Pick")).toList());
    }

    private void reading(LocalDate day, int hour, int minute, int above, int below, int unchanged) {
        reading(day, hour, minute, above, below, unchanged, 0, 0, 0, 0);
    }

    private void reading(LocalDate day, int hour, int minute, int above, int below, int unchanged, int upBy2,
                         int downBy2, int upBy5, int downBy5) {
        members.saveLiveBreadth(new MarketWatchRepository.LiveBreadth(day,
                CLOCK.epochOf(day, java.time.LocalTime.of(hour, minute)), above, below, unchanged,
                above + below + unchanged, above + below + unchanged + 1, upBy2, downBy2, upBy5, downBy5), 1);
    }

    @Test
    @DisplayName("today a minute at a time: the latest session's readings only, as the daemon took them")
    void todayAMinuteAtATime() throws IOException {
        LocalDate monday = LocalDate.of(2026, 11, 30);
        LocalDate tuesday = monday.plusDays(1);
        reading(monday, 15, 29, 900, 1800, 50);
        reading(tuesday, 9, 15, 1500, 1100, 150);
        reading(tuesday, 9, 16, 1600, 1050, 100);
        reading(tuesday, 9, 17, 0, 0, 0);

        List<Map<String, Object>> rows = rows(sql(11, "", tuesday));

        assertEquals(List.of(CLOCK.epochOf(tuesday, java.time.LocalTime.of(9, 15)),
                        CLOCK.epochOf(tuesday, java.time.LocalTime.of(9, 16))),
                rows.stream().map(row -> ((Number) row.get("time")).longValue()).toList(),
                "Monday's are an older session; a minute that priced nothing is left out");
        Map<String, Object> last = rows.getLast();
        assertEquals(Arrays.asList(1600, 1050, 550, 100, 2750),
                Arrays.asList(intOrNull(last.get("Above the previous close")), intOrNull(last.get("Below the previous close")),
                        intOrNull(last.get("Net (above less below)")), intOrNull(last.get("Unchanged")),
                        intOrNull(last.get("Stocks priced"))));
    }

    @Test
    @DisplayName("on hover, a session's stocks 2% and 5% or more above and below their previous close, exactly that much among them")
    void movesOnTheDay() throws IOException {
        List<LocalDate> days = sessions(LocalDate.of(2026, 11, 2), 2);
        Map<String, Double> today = Map.of("LEAP", 105.0, "JUMP", 102.0, "NEARLY", 101.99, "SLIP", 98.0, "DIVE", 94.0,
                "FLAT", 100.0);
        today.forEach((symbol, close) -> store(symbol, List.of(bar(days.get(0), 100, 100), bar(days.get(1), close, close))));
        counted();

        Map<String, Object> row = rows(sql(10, "", days.getFirst())).getLast();

        assertEquals(Arrays.asList(3, 2, 1, 2, 1), Arrays.asList(intOrNull(row.get("Above the previous close")),
                        intOrNull(row.get("Up 2% or more")), intOrNull(row.get("Up 5% or more")),
                        intOrNull(row.get("Down 2% or more")), intOrNull(row.get("Down 5% or more"))),
                "LEAP exactly 5% and JUMP exactly 2% count; NEARLY's 1.99% does not; SLIP exactly 2% down, DIVE 6%");

        reading(LocalDate.of(2026, 12, 1), 10, 0, 1500, 1100, 150, 400, 300, 60, 25);
        Map<String, Object> minute = rows(sql(11, "", LocalDate.of(2026, 12, 1))).getLast();
        assertEquals(Arrays.asList(400, 60, 300, 25), Arrays.asList(intOrNull(minute.get("Up 2% or more")),
                intOrNull(minute.get("Up 5% or more")), intOrNull(minute.get("Down 2% or more")),
                intOrNull(minute.get("Down 5% or more"))), "the minute chart's, as the daemon counted them");
        for (int id : List.of(10, 11)) {
            JsonNode chart = StreamSupport.stream(dashboard("10-market-watch.json").path("panels").spliterator(), false)
                    .filter(p -> p.path("id").asInt() == id).findFirst().orElseThrow();
            JsonNode hover = StreamSupport.stream(chart.path("fieldConfig").path("overrides").spliterator(), false)
                    .filter(o -> o.path("matcher").path("id").asText().equals("byRegexp")).findFirst().orElseThrow();
            for (String field : List.of("Up 2% or more", "Up 5% or more", "Down 2% or more", "Down 5% or more")) {
                assertTrue(field.matches(hover.path("matcher").path("options").asText()), id + " " + field);
            }
            Map<String, String> set = new LinkedHashMap<>();
            hover.path("properties").forEach(x -> set.put(x.path("id").asText(), x.path("value").toString()));
            assertEquals("{\"legend\":true,\"tooltip\":false,\"viz\":false}", set.get("custom.hideFrom"),
                    "panel " + id + ": on hover, not in the legend");
            assertEquals("{\"mode\":\"fixed\",\"fixedColor\":\"transparent\"}", set.get("color"), "panel " + id);
        }
    }

    @Test
    @DisplayName("v41 counts the 2% and 5% moves of every session from the bars held; the minutes read before have none")
    void migration() throws Exception {
        Database old = Database.open("jdbc:sqlite:" + directory.resolve("v39.db"), 5000);
        try {
            new SchemaMigrator(old).migrateTo(39);
            List<LocalDate> days = sessions(LocalDate.of(2026, 11, 2), 2);
            SqliteInstrumentRepository held = new SqliteInstrumentRepository(old);
            SqliteDailyBarRepository heldBars = new SqliteDailyBarRepository(old);
            for (Map.Entry<String, Double> stock : Map.of("LEAP", 106.0, "SLIP", 97.5, "FLAT", 100.0).entrySet()) {
                heldBars.upsert(held.findOrCreate(stock.getKey(), "NSE", "CASH"), List.of(bar(days.get(0), 100, 100),
                        bar(days.get(1), stock.getValue(), stock.getValue())), bar -> CLOCK.sessionOpenEpoch(bar.date()));
            }
            old.inTransaction(connection -> {
                try (Statement statement = connection.createStatement()) {
                    // A row as v35's evening step left it, made again by v41.
                    statement.execute("INSERT INTO market_session (session_date, ts_epoch, advances, declines, unchanged, "
                            + "compared, new_highs, new_lows, year_counted, computed_at) VALUES ('" + days.get(1)
                            + "', 1, 9, 9, 9, 27, 0, 0, 0, 1)");
                    statement.execute("INSERT INTO live_breadth (ts_epoch, session_date, above, below, unchanged, counted, "
                            + "asked, recorded_at) VALUES (1796000000, '2026-12-01', 1500, 1100, 150, 2750, 2760, 1)");
                }
            });

            new SchemaMigrator(old).migrate();

            List<Map<String, Object>> sessions = old.read(connection -> {
                List<Map<String, Object>> rows = new ArrayList<>();
                try (Statement statement = connection.createStatement();
                     ResultSet rs = statement.executeQuery("SELECT session_date, advances, declines, up_2pct, down_2pct, "
                             + "up_5pct, down_5pct FROM market_session WHERE compared > 0")) {
                    while (rs.next()) {
                        rows.add(Map.of("day", rs.getString(1), "counts", List.of(rs.getInt(2), rs.getInt(3), rs.getInt(4),
                                rs.getInt(5), rs.getInt(6), rs.getInt(7))));
                    }
                }
                return rows;
            });
            assertEquals(List.of(Map.of("day", days.get(1).toString(), "counts", List.of(1, 1, 1, 1, 1, 0))), sessions,
                    "LEAP 6% up, SLIP 2.5% down");
            assertEquals(Arrays.asList(null, null, null, null), old.read(connection -> {
                try (Statement statement = connection.createStatement();
                     ResultSet rs = statement.executeQuery("SELECT up_2pct, down_2pct, up_5pct, down_5pct FROM live_breadth")) {
                    rs.next();
                    return Arrays.asList(rs.getObject(1), rs.getObject(2), rs.getObject(3), rs.getObject(4));
                }
            }), "a minute read before has nothing to show, rather than zero");
        } finally {
            old.close();
        }
    }

    // ----- the moves by sector or industry -----

    private static CompanyProfile classified(String classification) {
        return new CompanyProfile(null, classification, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, List.of(), List.of(), List.of(), List.of());
    }

    /** A stock's closes, one a session from the first, with the classification its company page gives. */
    private void classifiedStock(String symbol, String classification, List<LocalDate> days, double... closes) {
        List<DailyBar> bars = new ArrayList<>();
        for (int i = 0; i < closes.length; i++) {
            bars.add(bar(days.get(i), closes[i], closes[i]));
        }
        store(symbol, bars);
        if (classification != null) {
            new SqliteCompanyProfileRepository(database).save(instruments.findOrCreate(symbol, "NSE", "CASH"),
                    classified(classification), 1);
        }
    }

    /** A moves panel's query (12 the pie, 14 the stocks) as Grafana sends it, with the page's range from {@code from} to {@code to}. */
    private String movesSql(int panel, String range, String move, String by, String pick, LocalDate from, LocalDate to)
            throws IOException {
        return movesSql(panel, range, move, "any", by, pick, from, to);
    }

    /** The same with the 52-week high/low choice {@code near}: any, hi2, hi5, lo2 or lo5. */
    private String movesSql(int panel, String range, String move, String near, String by, String pick, LocalDate from,
                            LocalDate to) throws IOException {
        JsonNode found = StreamSupport.stream(dashboard("10-market-watch.json").path("panels").spliterator(), false)
                .filter(p -> p.path("id").asInt() == panel).findFirst().orElseThrow();
        String sql = found.path("targets").get(0).path("rawQueryText").asText()
                .replace("${moves_range}", range).replace("${moves_filter}", move).replace("${moves_by}", by)
                .replace("${moves_near}", near).replace("${moves_pick:sqlstring}", "'" + pick + "'")
                .replace("$__from/1000", String.valueOf(CLOCK.sessionOpenEpoch(from)))
                .replace("$__to/1000", String.valueOf(CLOCK.sessionCloseEpoch(to)));
        assertTrue(!sql.contains("$"), sql);
        return sql;
    }

    /** The moves chart's slices as Grafana sends the query, nothing picked. */
    private Map<String, Integer> moves(String range, String move, String by, LocalDate from, LocalDate to)
            throws IOException {
        Map<String, Integer> slices = new LinkedHashMap<>();
        rows(movesSql(12, range, move, by, "", from, to))
                .forEach(row -> slices.put((String) row.get("Group"), ((Number) row.get("Moves")).intValue()));
        return slices;
    }

    /** The total line under the moves chart, as Grafana sends its query. */
    private String movesTotal(String range, String move, LocalDate from, LocalDate to) throws IOException {
        return (String) rows(movesSql(91, range, move, "sector", "", from, to)).get(0).get("Total");
    }

    @Test
    @DisplayName("moves by sector: each stock against its own previous close, a session at a time; today from the "
            + "daemon's prices until the evening batch counts the day's bars")
    void movesBySector() throws IOException {
        List<LocalDate> days = sessions(LocalDate.of(2026, 11, 2), 4);
        String bank = "Financial Services \u203a Private Sector Bank";
        classifiedStock("BANKA", bank, days, 100, 103, 103);
        classifiedStock("BANKB", bank, days, 100, 99, 97);
        classifiedStock("SOFT", "Software Products", days, 100, 102, 107.1);
        classifiedStock("CHEM", "Commodities \u203a Chemicals \u203a Chemicals & Petrochemicals \u203a Specialty Chemicals",
                days, 50, 50, 51.5);
        classifiedStock("NOPAGE", null, days, 10, 10.5, 10.5);
        counted();

        assertEquals(Map.of("Chemicals", 1, "Information Technology", 1), moves("1", "up2", "sector", days.get(0),
                days.get(3)), "today is the last session counted while nothing is read of the next: SOFT exactly 5%, CHEM 3%");
        assertEquals(Map.of("Financial Services", 1), moves("1", "down2", "sector", days.get(0), days.get(3)),
                "BANKB 2.02% down");
        assertEquals("Total: 2 companies", movesTotal("1", "up2", days.get(0), days.get(3)), "every slice added up");
        assertEquals("Total: 1 company", movesTotal("1", "down2", days.get(0), days.get(3)));

        members.saveLivePrices(days.get(3), CLOCK.epochOf(days.get(3), java.time.LocalTime.of(11, 0)), List.of(
                new MarketWatchRepository.LivePrice("NSE", "BANKA", 110, 103),
                new MarketWatchRepository.LivePrice("NSE", "BANKB", 97, 97),
                new MarketWatchRepository.LivePrice("NSE", "SOFT", 100, 107.1),
                new MarketWatchRepository.LivePrice("NSE", "CHEM", 49.95, 51.5)));
        assertEquals(Map.of("Financial Services", 1), moves("1", "up5", "sector", days.get(0), days.get(3)),
                "the session under way, from the prices: BANKA 6.8% up");
        assertEquals(Map.of("Chemicals", 1, "Information Technology", 1), moves("1", "down2", "sector", days.get(0),
                days.get(3)), "SOFT 6.6% and CHEM 3% down on the day");
        assertEquals(Map.of("Financial Services", 2, "Information Technology", 2, "Chemicals", 1, "Unclassified", 1),
                moves("3", "up2", "sector", days.get(0), days.get(3)),
                "the last three sessions, each against the session before: BANKA twice, SOFT twice, CHEM, and NOPAGE, "
                        + "whose company page is not read");
        assertEquals("Total: 4 companies, 6 moves", movesTotal("3", "up2", days.get(0), days.get(3)),
                "over several sessions a company counts once, and the moves the slices add up to follow");
        assertEquals(Map.of("Private Sector Bank", 2, "Software Products", 2, "Specialty Chemicals", 1,
                "Unclassified", 1), moves("3", "up2", "industry", days.get(0), days.get(3)), "by the last level named");
        assertEquals(List.of("Financial Services", "Information Technology", "Chemicals", "Unclassified"),
                new ArrayList<>(moves("3", "up2", "sector", days.get(0), days.get(3)).keySet()),
                "largest first, then by name");

        store("BANKA", List.of(bar(days.get(3), 103, 103)));
        store("BANKB", List.of(bar(days.get(3), 97, 97)));
        store("SOFT", List.of(bar(days.get(3), 107.1, 107.1)));
        store("CHEM", List.of(bar(days.get(3), 51.5, 51.5)));
        counted();
        assertEquals(Map.of(), moves("1", "up", "sector", days.get(0), days.get(3)),
                "once the evening batch has counted the day, its bars, all flat, stand in for the prices");
        assertEquals("Total: 0 companies", movesTotal("1", "up", days.get(0), days.get(3)), "none moved");
        assertEquals(Map.of("Financial Services", 1, "Information Technology", 1, "Unclassified", 1),
                moves("0", "up2", "sector", days.get(0), days.get(1)),
                "the page's range: its sessions only, the first of all with no close before it");
    }

    @Test
    @DisplayName("picking slices: a click on a slice adds it to the picked ones or drops it, the chart marks the picked "
            + "and the table lists only their stocks, all of them when none is picked")
    void movesPick() throws IOException {
        List<LocalDate> days = sessions(LocalDate.of(2026, 11, 2), 4);
        String bank = "Financial Services \u203a Private Sector Bank";
        classifiedStock("BANKA", bank, days, 100, 103, 106.09);
        classifiedStock("BANKB", bank, days, 100, 105, 110.25);
        classifiedStock("SOFT", "Software Products", days, 100, 102, 107.1);
        classifiedStock("CHEM", "Commodities \u203a Chemicals \u203a Chemicals & Petrochemicals \u203a Specialty Chemicals",
                days, 50, 50, 51.5);
        counted();
        LocalDate from = days.get(0);
        LocalDate to = days.get(3);

        Function<String, List<String>> stocks = pick -> {
            try {
                return rows(movesSql(14, "5", "up2", "sector", pick, from, to)).stream()
                        .map(r -> r.get("Symbol") + "@" + r.get("Group")).sorted().toList();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        };
        Function<String, List<String>> slices = pick -> {
            try {
                return rows(movesSql(12, "5", "up2", "sector", pick, from, to)).stream()
                        .map(r -> (String) r.get("Group")).toList();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        };
        List<String> all = stocks.apply("");
        assertTrue(all.size() >= 5, "every stock that moved, one row for each session: " + all);
        assertTrue(all.stream().anyMatch(x -> x.startsWith("SOFT@Information Technology")), all.toString());
        assertEquals(all, stocks.apply("|"), "nothing picked, a stray bar and all");
        assertEquals(List.of("Financial Services", "Information Technology", "Chemicals"), slices.apply(""),
                "no slice marked");

        List<String> banks = stocks.apply("Financial Services");
        assertTrue(!banks.isEmpty() && banks.stream().allMatch(x -> x.endsWith("@Financial Services")), banks.toString());
        assertEquals(all.stream().filter(x -> x.endsWith("@Financial Services")).toList(), banks);
        assertEquals(List.of("\u2714 Financial Services", "Information Technology", "Chemicals"),
                slices.apply("Financial Services"), "the picked slice is marked, and every slice is still there");

        // The link adds the clicked slice's name (marked or not) after the picked ones; an even number of clicks drops it.
        assertEquals(all.stream().filter(x -> !x.endsWith("@Chemicals")).toList(),
                stocks.apply("Financial Services|Information Technology"), "two picked");
        assertEquals(banks, stocks.apply("Financial Services|Chemicals|Chemicals"), "picked, then dropped");
        assertEquals(banks, stocks.apply("|Chemicals|Financial Services|\u2714 Chemicals"),
                "dropped by a click on the marked slice");
        assertEquals(all, stocks.apply("Chemicals|\u2714 Chemicals"), "all picked slices dropped: every stock again");
    }

    /** A day's bar with its own high, low and close. */
    private static DailyBar hlc(LocalDate day, double high, double low, double close) {
        return new DailyBar(day, close, high, low, close, 1000);
    }

    @Test
    @DisplayName("the 52-week high/low buttons keep the moves whose price that session was within 2% or 5% of the "
            + "stock's 52-week high or low; a stock with a split in the 52 weeks only under Any")
    void movesNearTheYearsHighOrLow() throws IOException {
        List<LocalDate> days = sessions(LocalDate.of(2026, 11, 2), 7);
        String chem = "Commodities \u203a Chemicals \u203a Chemicals & Petrochemicals \u203a Specialty Chemicals";
        double[][] peaker = {{101, 99, 100}, {91, 89, 90}, {86, 84, 85}, {81, 79, 80}, {97, 95, 96}, {99.5, 96, 99}};
        double[][] middle = {{101, 99, 100}, {91, 89, 90}, {91, 89, 90}, {91, 89, 90}, {91, 89, 90}, {96.5, 90, 96}};
        double[][] bottom = {{61, 59, 60}, {56, 54, 55}, {53, 51, 52}, {51, 50, 50}, {51, 50, 50}, {52, 50.5, 51.5}};
        double[][] splitter = {{201, 199, 200}, {201, 199, 200}, {101, 99, 100}, {101, 99, 100}, {101, 99, 100},
                {103.5, 100, 103}};
        double[][] faller = {{101, 99, 100}, {81, 79, 80}, {81, 79, 80}, {81, 79, 80}, {81, 79, 80}, {80, 77.5, 78}};
        Map<String, double[][]> stocks = new LinkedHashMap<>();
        stocks.put("PEAKER", peaker);
        stocks.put("MIDDLE", middle);
        stocks.put("BOTTOM", bottom);
        stocks.put("SPLITTER", splitter);
        stocks.put("FALLER", faller);
        for (Map.Entry<String, double[][]> stock : stocks.entrySet()) {
            List<DailyBar> bars = new ArrayList<>();
            for (int i = 0; i < stock.getValue().length; i++) {
                double[] b = stock.getValue()[i];
                bars.add(hlc(days.get(i), b[0], b[1], b[2]));
            }
            store(stock.getKey(), bars);
            new SqliteCompanyProfileRepository(database).save(instruments.findOrCreate(stock.getKey(), "NSE", "CASH"),
                    classified(chem), 1);
        }
        counted();
        LocalDate from = days.get(0);
        LocalDate to = days.get(6);
        java.util.function.BiFunction<String, String, List<String>> listed = (move, near) -> {
            try {
                return rows(movesSql(14, "1", move, near, "sector", "", from, to)).stream()
                        .map(r -> (String) r.get("Symbol")).sorted().toList();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        };

        assertEquals(List.of("BOTTOM", "MIDDLE", "PEAKER", "SPLITTER"), listed.apply("up2", "any"), "every 2% rise");
        assertEquals(List.of("PEAKER"), listed.apply("up2", "hi2"), "99 is within 2% of the year's high of 101");
        assertEquals(List.of("MIDDLE", "PEAKER"), listed.apply("up2", "hi5"), "and 96 within 5% of it");
        assertEquals(List.of(), listed.apply("up2", "lo2"), "51.5 is 3% over the low of 50");
        assertEquals(List.of("BOTTOM"), listed.apply("up2", "lo5"), "within 5% of it");
        assertEquals(List.of("FALLER"), listed.apply("down2", "lo2"), "78 a falling stock's within 2% of its low, 77.5");
        assertEquals("Total: 1 company", (String) rows(movesSql(91, "1", "up2", "hi2", "sector", "", from, to)).get(0)
                .get("Total"), "the total under the pie counts the same");
        assertEquals(Map.of("Chemicals", 2), rows(movesSql(12, "1", "up2", "hi5", "sector", "", from, to)).stream()
                .collect(java.util.stream.Collectors.toMap(r -> (String) r.get("Group"),
                        r -> ((Number) r.get("Moves")).intValue())), "and the pie");

        // The session under way: the 52 weeks run to the last bar and take in the price now.
        members.saveLivePrices(days.get(6), CLOCK.epochOf(days.get(6), java.time.LocalTime.of(11, 0)), List.of(
                new MarketWatchRepository.LivePrice("NSE", "PEAKER", 103, 99),
                new MarketWatchRepository.LivePrice("NSE", "MIDDLE", 99, 96),
                new MarketWatchRepository.LivePrice("NSE", "BOTTOM", 50.5, 51.5),
                new MarketWatchRepository.LivePrice("NSE", "SPLITTER", 106.5, 103)));
        assertEquals(List.of("MIDDLE", "PEAKER"), listed.apply("up2", "hi2"),
                "PEAKER at a new high, MIDDLE's 99 within 2% of 101; the stock with a split left out");
        assertEquals(List.of("MIDDLE", "PEAKER", "SPLITTER"), listed.apply("up2", "any"));
        assertEquals(List.of("MIDDLE", "PEAKER", "PEAKER"), rows(movesSql(14, "2", "up2", "hi2", "sector", "", from, to))
                .stream().map(r -> (String) r.get("Symbol")).sorted().toList(),
                "over two sessions each move against the 52 weeks up to its own session");
    }

    @Test
    @DisplayName("the moves chart's choices: today, 2% up and by sector to start with, set by buttons beside it and not "
            + "boxes at the top; the title says what is shown")
    void movesBoxes() throws IOException {
        JsonNode root = dashboard("10-market-watch.json");
        Map<String, JsonNode> boxes = new LinkedHashMap<>();
        root.path("templating").path("list").forEach(v -> boxes.put(v.path("name").asText(), v));
        assertEquals(List.of("scope", "moves_range", "moves_filter", "moves_near", "moves_by", "moves_pick",
                        "range_look_1", "range_look_5", "range_look_20", "range_look_60", "range_look_0",
                        "move_look_up2", "move_look_down2", "move_look_up5", "move_look_down5", "move_look_up",
                        "move_look_down", "near_look_any", "near_look_hi2", "near_look_hi5", "near_look_lo2",
                        "near_look_lo5", "near_words", "by_look_sector", "by_look_industry", "live_span", "live_shift"),
                new ArrayList<>(boxes.keySet()), "the choices before the looks that read them");
        Map<String, List<String>> options = new LinkedHashMap<>();
        for (String name : List.of("moves_range", "moves_filter", "moves_near", "moves_by")) {
            JsonNode box = boxes.get(name);
            assertEquals("custom", box.path("type").asText());
            assertFalse(box.path("multi").asBoolean(), name + ": one at a time");
            assertEquals(2, box.path("hide").asInt(), name + ": set by the buttons, not a box at the top");
            assertFalse(box.path("skipUrlSync").asBoolean(), name + ": the buttons set it in the link");
            List<String> pairs = new ArrayList<>();
            box.path("options").forEach(o -> pairs.add(o.path("text").asText() + "=" + o.path("value").asText()));
            assertEquals(String.join(", ", pairs.stream().map(x -> x.replace("=", " : ")).toList()),
                    box.path("query").asText(), name + ": the options and the query agree");
            assertEquals(pairs.getFirst(), box.path("current").path("text").asText() + "="
                    + box.path("current").path("value").asText(), name + ": the first option to start with");
            options.put(name, pairs);
        }
        assertEquals(List.of("today=1", "over the last 5 sessions=5", "over the last 20 sessions=20",
                "over the last 60 sessions=60", "over the page's time range=0"), options.get("moves_range"));
        assertEquals(List.of("up 2% or more=up2", "down 2% or more=down2", "up 5% or more=up5",
                "down 5% or more=down5", "up=up", "down=down"), options.get("moves_filter"));
        assertEquals(List.of("anywhere=any", "within 2% of the 52-week high=hi2", "within 5% of the 52-week high=hi5",
                "within 2% of the 52-week low=lo2", "within 5% of the 52-week low=lo5"), options.get("moves_near"));
        assertEquals(List.of("sector=sector", "industry=industry"), options.get("moves_by"));

        // Each button: its look marks it only when its own value is picked, and it changes only its own choice.
        Map<String, String> prefix = Map.of("moves_range", "range", "moves_filter", "move", "moves_near", "near", "moves_by", "by");
        JsonNode buttons = StreamSupport.stream(root.path("panels").spliterator(), false)
                .filter(p -> p.path("id").asInt() == 13).findFirst().orElseThrow();
        assertEquals("text", buttons.path("type").asText());
        assertEquals("html", buttons.path("options").path("mode").asText());
        String content = buttons.path("options").path("content").asText();
        java.util.regex.Matcher button = java.util.regex.Pattern
                .compile("<a href=\"([^\"]+)\"[^>]*style=\"([^\"]*)\"[^>]*>([^<]+)</a>").matcher(content);
        List<String> labels = new ArrayList<>();
        for (String name : options.keySet()) {
            for (String pair : options.get(name)) {
                String value = pair.substring(pair.indexOf('=') + 1);
                String look = prefix.get(name) + "_look_" + value;
                JsonNode variable = boxes.get(look);
                assertEquals("query", variable.path("type").asText(), look);
                assertEquals(2, variable.path("hide").asInt(), look);
                assertTrue(variable.path("skipUrlSync").asBoolean(), look + ": CSS has no place in the link");
                for (String other : options.get(name)) {
                    String picked = other.substring(other.indexOf('=') + 1);
                    String css = String.valueOf(rows(variable.path("query").asText()
                            .replace("${" + name + "}", picked)).getFirst().values().iterator().next());
                    assertEquals(picked.equals(value), css.contains("background-color"),
                            look + " with " + picked + " picked: " + css);
                    for (String declaration : css.split(";")) {
                        if (!declaration.isBlank()) {
                            String property = declaration.substring(0, declaration.indexOf(':')).trim();
                            assertTrue(StockLinksTest.KEPT_BY_GRAFANA.contains(property), "Grafana drops " + property);
                        }
                    }
                }

                assertTrue(button.find(), pair);
                labels.add(button.group(3));
                List<String> query = new ArrayList<>(List.of("${scope:queryparam}"));
                for (String choice : options.keySet()) {
                    query.add(choice.equals(name) ? "var-" + name + "=" + value : "${" + choice + ":queryparam}");
                }
                if (!name.equals("moves_by")) {
                    query.add("${moves_pick:queryparam}");
                }
                query.add("${__url_time_range}");
                assertEquals("/d/" + root.path("uid").asText() + "/market-watch?" + String.join("&", query),
                        button.group(1), pair + ": this page, its own choice, the others, the Charts show pick and the time kept");
                assertTrue(button.group(2).endsWith("${" + look + "}"), pair + ": its look last: " + button.group(2));
                for (String declaration : button.group(2).replaceAll("\\$\\{\\w+}", "").split(";")) {
                    if (!declaration.isBlank()) {
                        String property = declaration.substring(0, declaration.indexOf(':')).trim();
                        assertTrue(StockLinksTest.KEPT_BY_GRAFANA.contains(property), "Grafana drops " + property);
                    }
                }
            }
        }
        assertTrue(button.find(), "Show all");
        assertEquals("/d/" + root.path("uid").asText() + "/market-watch?${scope:queryparam}&${moves_range:queryparam}"
                + "&${moves_filter:queryparam}&${moves_near:queryparam}&${moves_by:queryparam}&${__url_time_range}", button.group(1),
                "Show all: the choices, the index and the time kept, the picked slices dropped");
        labels.add(button.group(3));
        assertFalse(button.find(), "no other buttons");
        assertEquals(List.of("Today", "Last 5 sessions", "Last 20 sessions", "Last 60 sessions", "Page's time range",
                "Up 2%+", "Down 2%+", "Up 5%+", "Down 5%+", "Up", "Down", "Any", "Within 2% of high", "Within 5% of high",
                "Within 2% of low", "Within 5% of low", "Sector", "Industry", "Show all"), labels);
        java.util.regex.Matcher style = java.util.regex.Pattern.compile("<div style=\"([^\"]*)\"").matcher(content);
        while (style.find()) {
            for (String declaration : style.group(1).split(";")) {
                if (!declaration.isBlank()) {
                    String property = declaration.substring(0, declaration.indexOf(':')).trim();
                    assertTrue(StockLinksTest.KEPT_BY_GRAFANA.contains(property), "Grafana drops " + property);
                }
            }
        }
        for (String heading : List.of("Date range", "Move", "52-week high / low", "Group by", "Picked slices")) {
            assertTrue(content.contains(">" + heading + "</div>"), heading + " heads its buttons");
        }

        JsonNode pie = StreamSupport.stream(root.path("panels").spliterator(), false)
                .filter(p -> p.path("id").asInt() == 12).findFirst().orElseThrow();
        assertTrue(pie.path("description").asText().contains("buttons on its left"), "the description says how");
        assertFalse(pie.path("description").asText().contains("box at the top"), pie.path("description").asText());
        assertEquals("piechart", pie.path("type").asText());
        assertEquals("Moves by ${moves_by:text}: stocks ${moves_filter:text} against the previous close${near_words}, "
                + "${moves_range:text}", pie.path("title").asText(),
                "Moves by sector: stocks up 2% or more against the previous close and within 2% of the 52-week high, today");
        Map<String, String> words = new LinkedHashMap<>();
        for (String near : List.of("any", "hi2", "hi5", "lo2", "lo5")) {
            words.put(near, String.valueOf(rows(boxes.get("near_words").path("query").asText()
                    .replace("${moves_near}", near)).getFirst().values().iterator().next()));
        }
        assertEquals(Map.of("any", "", "hi2", " and within 2% of the 52-week high", "hi5",
                " and within 5% of the 52-week high", "lo2", " and within 2% of the 52-week low", "lo5",
                " and within 5% of the 52-week low"), words, "the title's words for the 52-week choice, none for Any");
        assertTrue(boxes.get("near_words").path("skipUrlSync").asBoolean(), "words have no place in the link");
        assertTrue(pie.path("options").path("reduceOptions").path("values").asBoolean(), "a slice a row");
        assertEquals("[\"value\",\"percent\"]", pie.path("options").path("legend").path("values").toString());
    }

    @Test
    @DisplayName("the daily chart counts sessions from their bars, once the evening step has: never the session under way")
    void dailyChartIsCompletedSessions() throws IOException {
        List<LocalDate> days = sessions(LocalDate.of(2026, 11, 2), 3);
        store("UP", List.of(bar(days.get(0), 100, 100), bar(days.get(1), 101, 101)));
        store("DOWN", List.of(bar(days.get(0), 100, 100), bar(days.get(1), 99, 99)));
        counted();
        reading(days.get(2), 11, 0, 5, 1, 0);

        List<Map<String, Object>> rows = rows(sql(10, "", days.getFirst()));
        assertEquals(List.of(dayStart(days.get(1))),
                rows.stream().map(row -> ((Number) row.get("time")).longValue()).toList(),
                "the third session is under way: its readings are the minute chart's, not this one's");

        store("UP", List.of(bar(days.get(2), 102, 102)));
        store("DOWN", List.of(bar(days.get(2), 102, 102)));
        assertEquals(1, rows(sql(10, "", days.getFirst())).size(), "bars alone change nothing until they are counted");
        counted();
        rows = rows(sql(10, "", days.getFirst()));
        assertEquals(Arrays.asList(2, 0, 2), Arrays.asList(intOrNull(rows.getLast().get("Above the previous close")),
                intOrNull(rows.getLast().get("Below the previous close")), intOrNull(rows.getLast().get("Stocks counted"))),
                "counted from the day's bars by the evening step");
    }

    @Test
    @DisplayName("the minute chart runs from 09:15 of the latest session read to now, or to 15:30 once it has closed")
    void minuteChartFromTheOpen() throws IOException {
        JsonNode root = dashboard("10-market-watch.json");
        JsonNode panel = StreamSupport.stream(root.path("panels").spliterator(), false)
                .filter(p -> p.path("id").asInt() == 11).findFirst().orElseThrow();
        assertEquals("${live_span}", panel.path("timeFrom").asText());
        assertEquals("${live_shift}", panel.path("timeShift").asText());
        assertTrue(panel.path("hideTimeOverride").asBoolean(), "no 'Last 6300 seconds' over the chart");
        Map<String, String> windows = new LinkedHashMap<>();
        root.path("templating").path("list").forEach(v -> windows.put(v.path("name").asText(), v.path("query").asText()));
        for (String name : List.of("live_span", "live_shift")) {
            assertEquals(2, root.path("templating").path("list").get(List.copyOf(windows.keySet()).indexOf(name))
                    .path("hide").asInt(), name + " is no box at the top");
        }

        LocalDate day = LocalDate.of(2026, 12, 1);
        assertEquals(List.of("22500s", "0s"), window(windows, CLOCK.epochOf(day, java.time.LocalTime.of(11, 0))),
                "nothing read yet: a whole session's length, not moved");
        reading(day, 9, 15, 1, 1, 0);
        assertEquals(List.of("6300s", "0s"), window(windows, CLOCK.epochOf(day, java.time.LocalTime.of(11, 0))),
                "at 11:00: back to 09:15");
        assertEquals(List.of("22500s", "9000s"), window(windows, CLOCK.epochOf(day, java.time.LocalTime.of(18, 0))),
                "at 18:00: 09:15 to 15:30, moved back the two and a half hours since the close");
        assertEquals(List.of("22500s", "63000s"),
                window(windows, CLOCK.epochOf(day.plusDays(1), java.time.LocalTime.of(9, 0))),
                "before the next open: still the last session read");
    }

    /** The two hidden variables at {@code nowEpoch}: how long the chart spans and how far back it is moved. */
    private List<String> window(Map<String, String> queries, long nowEpoch) {
        List<String> values = new ArrayList<>();
        for (String name : List.of("live_span", "live_shift")) {
            String query = queries.get(name);
            assertTrue(query.contains("strftime('%s', 'now')"), name);
            values.add((String) rows(query.replace("strftime('%s', 'now')", String.valueOf(nowEpoch))).getFirst()
                    .values().iterator().next());
        }
        return values;
    }

    @Test
    @DisplayName("the year is 52 weeks: a high from longer ago does not stand in the way")
    void theYearIsFiftyTwoWeeks() throws IOException {
        // The peak is 380 days before the last session: inside what the query reads, outside the year it compares.
        LocalDate last = LocalDate.of(2026, 6, 17);
        List<LocalDate> days = sessions(last.minusDays(380), 400).stream().filter(day -> !day.isAfter(last)).toList();
        List<DailyBar> bars = new ArrayList<>();
        bars.add(bar(days.getFirst(), 200, 99));
        for (int i = 1; i < days.size(); i++) {
            bars.add(bar(days.get(i), days.get(i).equals(last) ? 102 : 101, 99));
        }
        store("PEAK", bars);
        counted();

        List<Map<String, Object>> rows = rows(sql(3, "", last));

        assertEquals(dayStart(last), ((Number) rows.getLast().get("time")).longValue());
        assertEquals("1", drawn(rows.getLast()), "the 200 high is 380 days before the last day");
    }

    @Test
    @DisplayName("a session with as many highs as lows ends a run: two up, one even, one up is no bias")
    void anEvenDayEndsARun() throws IOException {
        List<LocalDate> days = sessions(LocalDate.of(2025, 6, 2), 284);
        List<DailyBar> bars = new ArrayList<>();
        for (int i = 0; i < 280; i++) {
            bars.add(bar(days.get(i), 101, 99));
        }
        bars.add(bar(days.get(280), 102, 100));
        bars.add(bar(days.get(281), 103, 100));
        bars.add(bar(days.get(282), 103, 100));
        bars.add(bar(days.get(283), 104, 100));
        store("EVEN", bars);
        counted();

        List<Map<String, Object>> rows = rows(sql(3, "", days.get(283)));

        assertEquals(List.of("1", "1", "0", "1"),
                rows.subList(rows.size() - 4, rows.size()).stream().map(MarketWatchDashboardTest::drawn).toList());
    }

    @Test
    @DisplayName("the chart counts as a brute-force count does, over random prices, with a run under way at the start")
    void matchesABruteForceCount() throws IOException {
        Random random = new Random(7);
        List<LocalDate> days = sessions(LocalDate.of(2024, 9, 2), 560);
        Map<String, List<DailyBar>> stocks = new TreeMap<>();
        for (int s = 0; s < 9; s++) {
            // Two listed later: one gains a year behind it within the days compared, one never does.
            int listedAt = s < 7 ? 0 : 150 + 60 * (s - 6) * (s - 6);
            double price = 100;
            List<DailyBar> bars = new ArrayList<>();
            for (int i = listedAt; i < days.size(); i++) {
                price *= 1 + (random.nextDouble() - 0.5) * 0.06;
                double high = Math.round(price * (1 + random.nextDouble() * 0.02) * 100) / 100.0;
                double low = Math.round(price * (1 - random.nextDouble() * 0.02) * 100) / 100.0;
                bars.add(bar(days.get(i), high, low));
            }
            stocks.put("R" + s, bars);
            store("R" + s, bars);
        }
        LocalDate from = days.get(400);
        counted();

        List<String> got = rows(sql(3, "", from)).stream()
                .map(row -> dayOf(row.get("time")) + " " + drawn(row)
                        + " highs " + row.get("New highs") + " lows " + row.get("New lows")
                        + " of " + row.get("Stocks counted") + " average " + row.get("10-day average"))
                .toList();

        LocalDate start = from.minusDays(36);
        List<String> expected = new ArrayList<>();
        int side = 2;
        int run = 0;
        List<Integer> nets = new ArrayList<>();
        for (LocalDate day : days) {
            if (day.isBefore(start)) {
                continue;
            }
            int highs = 0;
            int lows = 0;
            int counted = 0;
            for (List<DailyBar> bars : stocks.values()) {
                DailyBar today = bars.stream().filter(b -> b.date().equals(day)).findFirst().orElse(null);
                if (today == null || ChronoUnit.DAYS.between(bars.getFirst().date(), day) < 364) {
                    continue;
                }
                counted++;
                List<DailyBar> year = bars.stream().filter(b -> b.date().isBefore(day)
                        && ChronoUnit.DAYS.between(b.date(), day) <= 364).toList();
                highs += today.high() > year.stream().mapToDouble(DailyBar::high).max().orElseThrow() ? 1 : 0;
                lows += today.low() < year.stream().mapToDouble(DailyBar::low).min().orElseThrow() ? 1 : 0;
            }
            int net = highs - lows;
            int now = Integer.signum(net);
            run = now == side ? run + 1 : 1;
            side = now;
            nets.add(net);
            Double average = nets.size() < 10 ? null
                    : nets.subList(nets.size() - 10, nets.size()).stream().mapToInt(Integer::intValue).sum() / 10.0;
            String bias = run >= 3 && now > 0 ? "Positive bias " : run >= 3 && now < 0 ? "Negative bias " : "";
            expected.add(day + " " + bias + net + " highs " + highs + " lows " + lows + " of " + counted
                    + " average " + average);
        }
        assertEquals(expected, got);
        assertTrue(got.stream().anyMatch(line -> line.contains("Positive bias"))
                && got.stream().anyMatch(line -> line.contains("Negative bias")), "both biases are exercised");
    }

    @Test
    @DisplayName("the summary: the whole market first, then each index's latest session, its bias and its run, in the order the settings give")
    void summary() throws IOException {
        List<LocalDate> days = scripted(true);
        List<DailyBar> two = new ArrayList<>();
        for (int i = 0; i < 280; i++) {
            two.add(bar(days.get(i), 101, 99));
        }
        for (int i = 0; i < 4; i++) {
            two.add(bar(days.get(280 + i), 102 + i, 100));
        }
        store("TWO", two);
        members.replace("NIFTY UP", 0, List.of("TWO"), "NSE", "test", 1);
        members.reorder("NIFTY TEST", 1);
        counted();

        List<Map<String, Object>> rows = rows(sql(2, "'NIFTY TEST','NIFTY UP'", days.getFirst()));

        assertEquals(List.of("Whole Market", "NIFTY UP", "NIFTY TEST"), rows.stream().map(row -> row.get("Index")).toList());
        // Every stock held, in an index or not: ONE and OUTSIDE on the last session (TWO's bars stop four sessions in,
        // NEWLY has no year behind it). Over the last ten: OUTSIDE alone, three days of all three, OUTSIDE alone, three
        // of ONE's new lows against OUTSIDE's new highs, and the two of them up.
        Map<String, Object> market = rows.get(0);
        assertEquals(Arrays.asList(format(days.get(288)), 2, 1.6, 2, 0, "None", "1 highs", 2, ""),
                Arrays.asList(market.get("As of"), market.get("Net new highs"), market.get("10-day average"),
                        market.get("New highs"), market.get("New lows"), market.get("Bias"),
                        market.get("Sessions in a row"), market.get("Members counted"), market.get("Index RSI (14)")),
                "the whole market is no index: no RSI");
        Map<String, Object> up = rows.get(1);
        assertEquals(Arrays.asList(format(days.get(283)), 1, 0.4, 1, 0, "Positive", "4 highs", 1),
                Arrays.asList(up.get("As of"), up.get("Net new highs"), up.get("10-day average"), up.get("New highs"),
                        up.get("New lows"), up.get("Bias"), up.get("Sessions in a row"), up.get("Members counted")));
        Map<String, Object> test = rows.get(2);
        assertEquals(Arrays.asList(format(days.get(288)), 1, 0.2, "None", "1 highs"),
                Arrays.asList(test.get("As of"), test.get("Net new highs"), test.get("10-day average"), test.get("Bias"),
                        test.get("Sessions in a row")));
    }

    private static String format(LocalDate day) {
        return day.getDayOfMonth() + " " + day.getMonth().getDisplayName(java.time.format.TextStyle.SHORT,
                java.util.Locale.ENGLISH);
    }

    @Test
    @DisplayName("the list: every stock in the whole market that made a new high or low on the latest session, against the year before")
    void latestHighsAndLows() throws IOException {
        List<LocalDate> days = scripted(true);
        List<DailyBar> sliding = new ArrayList<>();
        for (int i = 0; i < days.size(); i++) {
            sliding.add(bar(days.get(i), 400 - i, 390 - i));
        }
        store("SLIDE", sliding);
        members.replace("NIFTY BROAD", 1, List.of("ONE", "NEWLY"), "NSE", "test", 1);
        counted();

        List<Map<String, Object>> rows = rows(sql(4, "'NIFTY TEST'", days.getFirst()));

        assertEquals(List.of("ONE", "OUTSIDE", "SLIDE"), rows.stream().map(row -> row.get("Symbol")).toList(),
                "highs first; OUTSIDE and SLIDE are in no index and listed all the same, whatever the indices picked; "
                        + "NEWLY has no year behind it");
        List<List<Object>> shown = rows.stream().map(row -> Arrays.asList(row.get("New"), row.get("Day's high"),
                row.get("Previous high"), row.get("Day's low"), row.get("Previous low"), row.get("In"),
                row.get("Session"))).toList();
        String last = days.get(288).toString();
        assertEquals(List.of(
                Arrays.asList("High", 106.0, 105.0, null, null, "NIFTY TEST, NIFTY BROAD", last),
                Arrays.asList("High", 388.0, 387.0, null, null, "", last),
                Arrays.asList("Low", null, null, 102.0, 103.0, "", last)), shown,
                "the indices a stock is in, in the settings' order; blank for one in none");

        Map<String, Object> market = rows(sql(2, "'NIFTY TEST'", days.getFirst())).getFirst();
        assertEquals("Whole Market", market.get("Index"));
        assertEquals(List.of(((Number) market.get("New highs")).intValue(),
                        ((Number) market.get("New lows")).intValue()),
                List.of((int) rows.stream().filter(row -> row.get("New").toString().startsWith("High")).count(),
                        (int) rows.stream().filter(row -> row.get("New").toString().endsWith("ow")).count()),
                "the list adds up to the Whole Market row above it");
    }

    @Test
    @DisplayName("no Index box: the Charts show box lists the whole market, then the indices in the settings' order; "
            + "CAN SLIM and Stock Trend link here")
    void pickerAndLinks() throws IOException {
        members.replace("NIFTY SMALLCAP 250", 2, List.of("A"), "NSE", "test", 1);
        members.replace("NIFTY 50", 0, List.of("B"), "NSE", "test", 1);
        members.replace("SENSEX", 1, List.of("B"), "NSE", "settings", 1);
        JsonNode root = dashboard("10-market-watch.json");
        JsonNode variable = root.path("templating").path("list").get(0);
        assertEquals("scope", variable.path("name").asText());
        assertEquals(List.of("Whole Market", "NIFTY 50", "SENSEX", "NIFTY SMALLCAP 250"),
                rows(variable.path("query").asText()).stream().map(row -> row.get("name")).toList());
        assertFalse(Files.readString(DASHBOARDS.resolve("10-market-watch.json")).contains("${index"),
                "no link or query still reads the Index box");
        List<JsonNode> panels = StreamSupport.stream(root.path("panels").spliterator(), false).toList();
        assertTrue(panels.stream().noneMatch(p -> p.has("repeat")), "no row repeated for each index: no RSI charts");
        assertEquals(List.of(3, 10, 11, 13, 12, 91, 14, 21, 4), panels.subList(panels.size() - 9, panels.size()).stream()
                        .map(p -> p.path("id").asInt()).toList(),
                "the latest session's table, the whole market's net new highs, its advances and declines a day and "
                        + "today's a minute at a time, the moves chart's buttons, the chart, its total and its stocks, then a row of "
                        + "its own for the list");

        for (String page : new String[]{"06-canslim.json", "04-stock-trend.json"}) {
            assertTrue(HeaderLinkGroupsTest.reaches(dashboard(page), root), page + " opens Market Watch from its header");
        }
        for (String page : new String[]{"06-canslim.json", "13-wedge-pop.json", "11-liquidity-float.json",
                "08-markets.json", "09-institutional.json", "12-announcements.json"}) {
            assertTrue(HeaderLinkGroupsTest.reaches(root, dashboard(page)), "Market Watch's header opens " + page);
        }
    }

    @Test
    @DisplayName("figures shown only on hover are drawn invisibly: Grafana leaves a field hidden from a chart out of its "
            + "tooltip too")
    void hoverOnlyFigures() throws IOException {
        try (java.nio.file.DirectoryStream<Path> files = Files.newDirectoryStream(DASHBOARDS, "*.json")) {
            for (Path file : files) {
                for (JsonNode panel : dashboard(file.getFileName().toString()).path("panels")) {
                    for (JsonNode override : panel.path("fieldConfig").path("overrides")) {
                        for (JsonNode property : override.path("properties")) {
                            JsonNode hide = property.path("value");
                            assertFalse(property.path("id").asText().equals("custom.hideFrom")
                                            && hide.path("viz").asBoolean() && !hide.path("tooltip").asBoolean(),
                                    file.getFileName() + " panel " + panel.path("id") + " " + override.path("matcher")
                                            + ": hidden from the chart, so missing from the tooltip as well");
                        }
                    }
                }
            }
        }
        JsonNode chart = StreamSupport.stream(dashboard("10-market-watch.json").path("panels").spliterator(), false)
                .filter(p -> p.path("id").asInt() == 3).findFirst().orElseThrow();
        JsonNode hover = StreamSupport.stream(chart.path("fieldConfig").path("overrides").spliterator(), false)
                .filter(o -> "New highs".matches(o.path("matcher").path("options").asText())).findFirst()
                .orElseThrow();
        Map<String, String> set = new LinkedHashMap<>();
        hover.path("properties").forEach(x -> set.put(x.path("id").asText(), x.path("value").toString()));
        assertEquals("{\"legend\":true,\"tooltip\":false,\"viz\":false}", set.get("custom.hideFrom"),
                "the day's new highs: on hover, not in the legend");
        assertEquals("{\"mode\":\"fixed\",\"fixedColor\":\"transparent\"}", set.get("color"), "drawn in no colour");
        assertEquals("0", set.get("custom.lineWidth"));
        assertEquals("0", set.get("custom.fillOpacity"));
        assertEquals("\"hidden\"", set.get("custom.axisPlacement"), "a scale of its own: the bars keep theirs");
    }

    @Test
    @DisplayName("each daily chart has one bar series, coloured by sign: with two, Grafana adds an empty point a session "
            + "after the last, which hovers as today with the last session's figures")
    void oneBarSeriesPerChart() throws IOException {
        Map<Integer, String> bars = Map.of(3, "Net new highs", 10, "Net (above less below)");
        for (JsonNode panel : dashboard("10-market-watch.json").path("panels")) {
            if (!panel.path("type").asText().equals("timeseries")) {
                continue;
            }
            int id = panel.path("id").asInt();
            List<String> drawn = barSeries(panel);
            assertTrue(drawn.size() <= 1, "panel " + id + ": " + drawn);
            if (bars.containsKey(id)) {
                assertEquals(List.of(bars.get(id)), drawn);
                assertEquals(List.of("red", "green"), signColours(panel, bars.get(id)), "panel " + id);
            }
        }
        for (int id : List.of(3, 7, 8, 10)) {
            JsonNode panel = StreamSupport.stream(dashboard("10-market-watch.json").path("panels").spliterator(), false)
                    .filter(p -> p.path("id").asInt() == id).findFirst().orElseThrow();
            assertTrue(panel.path("targets").get(0).path("rawQueryText").asText()
                    .matches("(?s).*CAST\\(strftime\\('%s', session_date\\) AS INTEGER\\) - 19800 AS (time|ts),.*"),
                    "panel " + id + ": a session drawn from the start of its day");
            assertTrue(StreamSupport.stream(panel.path("fieldConfig").path("overrides").spliterator(), false)
                    .anyMatch(o -> o.path("matcher").path("options").asText().equals("time")
                            && o.path("properties").get(0).path("value").asText().equals("time:D MMM YYYY")),
                    "panel " + id + ": the hover names the day, not a time of it");
        }
    }

    @Test
    @DisplayName("the layout: the market's state first, then three pairs side by side: averages, net new highs, advances; "
            + "the moves by sector under the advances, its buttons on its left, its total under it")
    void layout() throws IOException {
        Map<Integer, JsonNode> at = new LinkedHashMap<>();
        dashboard("10-market-watch.json").path("panels").forEach(p -> at.put(p.path("id").asInt(), p.path("gridPos")));
        assertEquals(List.of(1, 90, 7, 5, 8, 2, 3, 10, 11, 13, 12, 91, 14, 21, 4), new ArrayList<>(at.keySet()));
        assertEquals(List.of(0, 2, 24), List.of(at.get(7).path("x").asInt(), at.get(7).path("y").asInt(),
                at.get(7).path("w").asInt()));
        int below = at.get(7).path("y").asInt() + at.get(7).path("h").asInt();
        // Left and right panel of each row, top to bottom: the averages table and chart, the net new highs table and
        // chart, then the advances a session and today's a minute at a time.
        // Every pair halves its row.
        for (List<Integer> pair : List.of(List.of(5, 8, 12), List.of(2, 3, 12), List.of(10, 11, 12))) {
            int split = pair.get(2);
            JsonNode left = at.get(pair.get(0));
            JsonNode right = at.get(pair.get(1));
            assertEquals(List.of(0, below, split, split, below, 24 - split), List.of(left.path("x").asInt(),
                    left.path("y").asInt(), left.path("w").asInt(), right.path("x").asInt(), right.path("y").asInt(),
                    right.path("w").asInt()), "panels " + pair.subList(0, 2) + " side by side, with no gap above");
            assertEquals(left.path("h").asInt(), right.path("h").asInt(), "panels " + pair.subList(0, 2) + " are as tall");
            below += left.path("h").asInt();
        }
        assertEquals(List.of(0, below, 5, 5, below, 9, 14, below, 10), List.of(at.get(13).path("x").asInt(),
                at.get(13).path("y").asInt(), at.get(13).path("w").asInt(), at.get(12).path("x").asInt(),
                at.get(12).path("y").asInt(), at.get(12).path("w").asInt(), at.get(14).path("x").asInt(),
                at.get(14).path("y").asInt(), at.get(14).path("w").asInt()),
                "the moves by sector right under the advances, its buttons on its left and its stocks on its right");
        int chart = at.get(12).path("h").asInt();
        assertEquals(List.of(5, below + chart, 9), List.of(at.get(91).path("x").asInt(), at.get(91).path("y").asInt(),
                at.get(91).path("w").asInt()), "the total right under the chart, as wide");
        int tall = chart + at.get(91).path("h").asInt();
        assertEquals(tall, at.get(13).path("h").asInt(), "the buttons as tall as the chart and its total");
        assertEquals(tall, at.get(14).path("h").asInt(), "the stocks as tall as the chart and its total");
        below += tall;
        assertEquals(below, at.get(21).path("y").asInt(), "the stocks list follows");
    }

    /** The fields a chart draws as bars: its default style unless an override says otherwise, and not hidden. */
    private static List<String> barSeries(JsonNode panel) {
        String style = panel.path("fieldConfig").path("defaults").path("custom").path("drawStyle").asText("line");
        List<String> drawn = new ArrayList<>();
        for (String field : fieldsOf(panel)) {
            String own = style;
            boolean hidden = false;
            for (JsonNode override : panel.path("fieldConfig").path("overrides")) {
                String options = override.path("matcher").path("options").asText();
                boolean matches = override.path("matcher").path("id").asText().equals("byRegexp")
                        ? field.matches(options) : field.equals(options);
                if (!matches) {
                    continue;
                }
                for (JsonNode property : override.path("properties")) {
                    if (property.path("id").asText().equals("custom.drawStyle")) {
                        own = property.path("value").asText();
                    }
                    if (property.path("id").asText().equals("custom.hideFrom")) {
                        hidden = property.path("value").path("viz").asBoolean();
                    }
                }
            }
            if (own.equals("bars") && !hidden) {
                drawn.add(field);
            }
        }
        return drawn;
    }

    /** The number columns a panel's query names, read from its SELECT list's quoted aliases. */
    private static List<String> fieldsOf(JsonNode panel) {
        String sql = panel.path("targets").get(0).path("rawQueryText").asText();
        String last = sql.substring(sql.lastIndexOf("SELECT "));
        List<String> names = new ArrayList<>();
        java.util.regex.Matcher alias = java.util.regex.Pattern.compile("AS \"([^\"]+)\"").matcher(last);
        while (alias.find()) {
            names.add(alias.group(1));
        }
        return names;
    }

    /** The colours of a field's thresholds, lowest first, as an override sets them. */
    private static List<String> signColours(JsonNode panel, String field) {
        for (JsonNode override : panel.path("fieldConfig").path("overrides")) {
            if (!override.path("matcher").path("options").asText().equals(field)) {
                continue;
            }
            for (JsonNode property : override.path("properties")) {
                if (property.path("id").asText().equals("thresholds")) {
                    List<String> colours = new ArrayList<>();
                    property.path("value").path("steps").forEach(step -> colours.add(step.path("color").asText()));
                    return colours;
                }
            }
        }
        return List.of();
    }

    // ----- the whole market's breadth -----

    @Test
    @DisplayName("breadth: stocks above and below their 10, 20, 50 and 200-day averages, as a brute-force count has them")
    void breadthMatchesABruteForceCount() {
        Random random = new Random(11);
        List<LocalDate> days = sessions(LocalDate.of(2025, 1, 6), 260);
        Map<String, List<DailyBar>> stocks = new TreeMap<>();
        for (int s = 0; s < 12; s++) {
            // Three listed later, so some days count them for the short averages and not the long ones.
            int listedAt = s < 9 ? 0 : 150 + 30 * (s - 8);
            double price = 100;
            List<DailyBar> bars = new ArrayList<>();
            for (int i = listedAt; i < days.size(); i++) {
                // One stock that does not move: its close equals every average and is neither above nor below.
                price = s == 0 ? 100 : Math.round(price * (1 + (random.nextDouble() - 0.5) * 0.05) * 100) / 100.0;
                bars.add(bar(days.get(i), price + 1, price - 1));
            }
            stocks.put("B" + s, bars);
            store("B" + s, bars);
        }
        new SqliteMarketWatchRepository(database).rebuildBreadth("CASH", 1_795_000_000L);

        for (LocalDate day : List.of(days.get(9), days.get(60), days.get(199), days.get(259))) {
            for (int n : List.of(10, 20, 50, 200)) {
                int above = 0;
                int below = 0;
                int counted = 0;
                for (List<DailyBar> bars : stocks.values()) {
                    int at = -1;
                    for (int i = 0; i < bars.size(); i++) {
                        if (bars.get(i).date().equals(day)) {
                            at = i;
                        }
                    }
                    if (at + 1 < n) {
                        continue;
                    }
                    double average = bars.subList(at + 1 - n, at + 1).stream().mapToDouble(DailyBar::close).sum() / n;
                    double difference = Math.round((bars.get(at).close() - average) * 1e6) / 1e6;
                    counted++;
                    above += difference > 0 ? 1 : 0;
                    below += difference < 0 ? 1 : 0;
                }
                List<Map<String, Object>> stored = rows("SELECT above, below, counted, stocks FROM market_breadth "
                        + "WHERE session_date = '" + day + "' AND sma_days = " + n);
                if (counted == 0) {
                    assertTrue(stored.isEmpty(), day + " " + n + ": no stock has the sessions for it");
                } else {
                    assertEquals(List.of(above, below, counted), List.of(stored.getFirst().get("above"),
                            stored.getFirst().get("below"), stored.getFirst().get("counted")), day + " " + n);
                }
            }
        }
    }

    private void breadth(String day, int sma, int above, int below, int counted, int stocks) {
        database.inTransaction(connection -> {
            try (var insert = connection.prepareStatement("INSERT INTO market_breadth (session_date, sma_days, above, below, "
                    + "counted, stocks, ts_epoch, computed_at) VALUES (?,?,?,?,?,?,?,1)")) {
                insert.setString(1, day);
                insert.setInt(2, sma);
                insert.setInt(3, above);
                insert.setInt(4, below);
                insert.setInt(5, counted);
                insert.setInt(6, stocks);
                insert.setLong(7, CLOCK.sessionOpenEpoch(LocalDate.parse(day)));
                insert.executeUpdate();
            }
        });
    }

    /** A session's four averages, each + (more above than below) or not. */
    private void session(String day, boolean p10, boolean p20, boolean p50, boolean p200) {
        int sma = 0;
        for (boolean plus : new boolean[]{p10, p20, p50, p200}) {
            breadth(day, List.of(10, 20, 50, 200).get(sma++), plus ? 60 : 40, plus ? 40 : 60, 100, 110);
        }
    }

    @Test
    @DisplayName("the slide's grid: each session's state, and on hover where it sits, for all nine cells; the grid in the (i)")
    void theMarketStateGrid() throws IOException {
        Object[][] cases = {
                // 10, 20, 50, 200 + or not, and the state the grid gives it
                {true, false, false, true, "Worsening or weak but strengthening"},
                {true, true, true, false, "Improving or strong but weakening"},
                {false, false, false, true, "Worsening or weak but strengthening"},
                {false, true, true, true, "Improving or strong but weakening"},
                {true, true, true, true, "Strong or overbought"},
                {false, false, true, true, "Worsening or weak but strengthening"},
                {true, false, false, false, "Worsening or weak but strengthening"},
                {true, true, false, false, "Improving or strong but weakening"},
                {false, false, false, false, "Weak or oversold"}};
        List<String> expected = new ArrayList<>();
        LocalDate day = LocalDate.of(2026, 3, 2);
        for (Object[] c : cases) {
            session(day.toString(), (boolean) c[0], (boolean) c[1], (boolean) c[2], (boolean) c[3]);
            expected.add(c[4] + " | 10, 20-day: " + pair((boolean) c[0], (boolean) c[1]) + " | 50, 200-day: "
                    + pair((boolean) c[2], (boolean) c[3]));
            day = day.plusDays(1);
        }

        List<Map<String, Object>> states = rows(sql(7, "''", day));
        List<Object> shown = new ArrayList<>(states.stream().map(row -> row.get("Market state")).toList());
        assertEquals(null, shown.removeLast(), "the last session ends with its own day, not at now");
        assertEquals(dayStart(day), ((Number) states.getLast().get("time")).longValue(),
                "the day after the last session (each is drawn from the start of its day)");
        assertEquals(expected, shown);

        JsonNode timeline = StreamSupport.stream(dashboard("10-market-watch.json").path("panels").spliterator(), false)
                .filter(p -> p.path("id").asInt() == 7).findFirst().orElseThrow();
        List<List<String>> grid = new ArrayList<>();
        for (String line : PanelHelp.text(timeline).split("\n")) {
            if (line.startsWith("| **")) {
                grid.add(Arrays.stream(line.replaceAll("<[^>]+>", "").replace("**", "").split("\\|"))
                        .map(String::trim).filter(cell -> !cell.isEmpty()).toList());
            }
        }
        assertEquals(List.of(
                List.of("One of each", "Worsening or weak but strengthening", "Improving or strong but weakening",
                        "Worsening or weak but strengthening"),
                List.of("Both +", "Improving or strong but weakening", "Strong or overbought",
                        "Improving or strong but weakening"),
                List.of("Both -", "Worsening or weak but strengthening", "Worsening or weak but strengthening",
                        "Weak or oversold")), grid, "the (i) holds the grid the latest-session table used to");
        assertTrue(StreamSupport.stream(dashboard("10-market-watch.json").path("panels").spliterator(), false)
                .noneMatch(p -> p.path("id").asInt() == 6), "no table of its own for the latest session");
    }

    /** Two averages as the hover names them, with the share above each (60% for a +, 40% for a -, as stored here). */
    private static String pair(boolean first, boolean second) {
        String both = first && second ? "both +" : !first && !second ? "both -" : "one of each";
        return both + " (" + (first ? 60 : 40) + "%, " + (second ? 60 : 40) + "% above)";
    }

    @Test
    @DisplayName("a session counts for the state only once half the stocks have 200 sessions behind them")
    void stateNeedsTheAveragesCounted() throws IOException {
        session("2026-03-02", true, true, true, true);
        breadth("2026-03-03", 10, 60, 40, 100, 110);
        breadth("2026-03-03", 20, 60, 40, 100, 110);
        breadth("2026-03-03", 50, 60, 40, 100, 110);
        breadth("2026-03-03", 200, 30, 20, 50, 110);

        assertEquals(Arrays.asList("Strong or overbought", null), rows(sql(7, "''", LocalDate.of(2026, 3, 2))).stream()
                .map(row -> row.get("Market state") == null ? null : row.get("Market state").toString().split(" \\| ")[0])
                .toList(), "the 3rd is not counted: the 2nd is the last, ended with its day");
        List<Map<String, Object>> chart = rows(sql(8, "''", LocalDate.of(2026, 3, 2)));
        assertEquals(Arrays.asList(60.0, null), chart.stream().map(row -> row.get("Above 200-day")).toList(),
                "50 of 110 stocks is not enough to draw");
    }

    @Test
    @DisplayName("the breadth table: the latest session's shares above and below, its sign, and the change over five sessions")
    void breadthTable() throws IOException {
        LocalDate day = LocalDate.of(2026, 3, 2);
        for (int i = 0; i < 6; i++) {
            for (int sma : List.of(10, 20, 50, 200)) {
                breadth(day.plusDays(i).toString(), sma, 40 + 2 * i, 58 - 2 * i, 100, 110);
            }
        }

        List<Map<String, Object>> rows = rows(sql(5, "''", day));

        assertEquals(List.of("10-day", "20-day", "50-day", "200-day"), rows.stream().map(row -> row.get("Average")).toList());
        Map<String, Object> ten = rows.getFirst();
        assertEquals(Arrays.asList("7 Mar 2026", 50.0, 48.0, "+", 10.0, 50, 48, 100),
                Arrays.asList(ten.get("As of"), ten.get("% above"), ten.get("% below"), ten.get("Sign"),
                        ten.get("% above, change over 5 sessions"), ten.get("Stocks above"), ten.get("Stocks below"),
                        ten.get("Stocks counted")));
    }
}
