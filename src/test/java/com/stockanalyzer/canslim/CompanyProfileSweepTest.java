package com.stockanalyzer.canslim;

import com.stockanalyzer.store.CompanyProfileRepository;
import com.stockanalyzer.store.Database;
import com.stockanalyzer.store.TestDatabase;
import com.stockanalyzer.store.jdbc.SqliteCompanyProfileRepository;
import com.stockanalyzer.store.jdbc.SqliteInstrumentRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The rotation over the whole market that {@code ops/bin/screener-sweep.sh} runs: who is next in line, and that
 * nobody is asked about twice before everybody has had a turn.
 */
class CompanyProfileSweepTest {

    private static final long NOW = 1_793_000_000L;
    private static final long DAY = 86_400L;

    @TempDir
    Path directory;

    private Database database;
    private CompanyProfileRepository profiles;
    private SqliteInstrumentRepository instruments;
    private CompanyProfile welspun;
    private final List<String> asked = new ArrayList<>();

    @BeforeEach
    void setUp() throws IOException {
        database = TestDatabase.open(directory);
        profiles = new SqliteCompanyProfileRepository(database);
        instruments = new SqliteInstrumentRepository(database);
        try (InputStream in = CompanyProfileSweepTest.class.getResourceAsStream("/screener/company-welspunliv.html")) {
            welspun = ScreenerCompanyParser.profile(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    @Test
    @DisplayName("the line is the never-read (traded ones first, then by name), then the oldest copy, however fresh")
    void lineOrder() {
        id("NEWB");
        id("NEWA");
        id("TRADEDNEW");
        profiles.save(id("OLD"), welspun, NOW - 200 * DAY);
        profiles.save(id("OLDER"), welspun, NOW - 100 * DAY);
        profiles.save(id("FRESH"), welspun, NOW - DAY);

        CompanyProfileService.Result result = service(clockAt(NOW)).sweep(List.of("tradednew"), 10);

        assertEquals(List.of("TRADEDNEW", "NEWA", "NEWB", "OLD", "OLDER", "FRESH"), asked);
        assertEquals(6, result.fetched());
    }

    @Test
    @DisplayName("only as many pages as the budget, and the rest of the line waits for the next run")
    void budget() {
        for (String symbol : List.of("AAA", "BBB", "CCC", "DDD")) {
            id(symbol);
        }

        CompanyProfileService.Result result = service(clockAt(NOW)).sweep(List.of(), 3);

        assertEquals(List.of("AAA", "BBB", "CCC"), asked);
        assertEquals(3, result.fetched());
        assertTrue(profiles.fetchedAt(id("DDD")).isEmpty());
    }

    @Test
    @DisplayName("nobody is asked about twice before every company has been read once, however many runs it takes")
    void noRepeatUntilTheListIsExhausted() {
        List<String> everyone = List.of("AAA", "BBB", "CCC", "DDD", "EEE", "FFF", "GGG");
        everyone.forEach(this::id);
        AtomicLong seconds = new AtomicLong(NOW);   // each run starts later than the last
        Clock ticking = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return Instant.ofEpochSecond(seconds.get());
            }
        };

        for (int run = 0; run < 3; run++) {
            service(ticking).sweep(List.of("DDD"), 3);
            seconds.addAndGet(3_600);
        }

        List<String> firstRound = asked.subList(0, 7);
        assertEquals(new HashSet<>(everyone), new HashSet<>(firstRound), "seven pages cover the seven companies");
        assertEquals(7, new HashSet<>(firstRound).size(), "and none of them twice");
        assertEquals("DDD", firstRound.get(0), "a traded one leads the first round");
        assertEquals(firstRound.get(0), asked.get(7), "only then does the oldest copy come round again");
        assertEquals(9, asked.size());
    }

    @Test
    @DisplayName("a company read by hand moves to the back of the line")
    void readByHandIsNotAskedAgain() {
        id("AAA");
        id("BBB");
        profiles.save(id("HANDMADE"), welspun, NOW - 60);

        service(clockAt(NOW)).sweep(List.of(), 2);

        assertEquals(List.of("AAA", "BBB"), asked, "HANDMADE was read a minute ago, so it waits for the others");
    }

    @Test
    @DisplayName("a refusal ends the run and the company it refused is still first in line next time")
    void aRefusalKeepsItsPlace() {
        id("AAA");
        id("BBB");
        id("CCC");
        CompanyFundamentalsClient limited = new CompanyFundamentalsClient() {
            @Override
            public Optional<CompanyFundamentals> fetch(String symbol) {
                return Optional.empty();
            }

            @Override
            public Optional<CompanyProfile> fetchProfile(String symbol) {
                asked.add(symbol);
                if (symbol.equals("BBB")) {
                    throw new ScreenerException("screener.in is still rate limiting (HTTP 429)", false);
                }
                return Optional.of(welspun);
            }
        };

        CompanyProfileService.Result result = new CompanyProfileService(limited, profiles, instruments,
                clockAt(NOW), "NSE", "CASH").sweep(List.of(), 10);
        assertEquals(List.of("AAA", "BBB"), asked, "nothing is asked after the refusal");
        assertEquals(1, result.fetched());
        assertTrue(result.stoppedBy().contains("429"));

        asked.clear();
        service(clockAt(NOW + 3_600)).sweep(List.of(), 1);
        assertEquals(List.of("BBB"), asked, "BBB was never read, so it leads the next run");
    }

    @Test
    @DisplayName("a page with nothing on the company counts as read, so it rotates like the rest")
    void emptyPagesRotate() {
        long etf = id("ETFX");

        service(clockAt(NOW), symbol -> Optional.empty()).sweep(List.of(), 1);

        assertEquals(Optional.of(NOW), profiles.fetchedAt(etf));
    }

    @Test
    @DisplayName("an instrument of another exchange or segment is not in the line")
    void onlyThisMarket() {
        id("AAA");
        instruments.findOrCreate("FUT1", "NSE", "FNO");
        instruments.findOrCreate("BSE1", "BSE", "CASH");

        service(clockAt(NOW)).sweep(List.of(), 10);

        assertEquals(List.of("AAA"), asked);
    }

    @Test
    @DisplayName("a listing on BSE alone is in the line, asked for by its scrip code, and its profile is kept for it; one with no code is left out")
    void bseOnlyByScripCode() {
        id("AAA");
        long coated = instruments.findOrCreate("ACTIVE", "BSE", "CASH");
        instruments.findOrCreate("NOCODE", "BSE", "CASH");

        CompanyProfileService.Result result = bseService(clockAt(NOW), java.util.Map.of("ACTIVE", "541144")::get)
                .sweep(List.of(), 10);

        assertEquals(List.of("AAA", "541144"), asked, "both never read, so by symbol; the BSE name is asked for by its code");
        assertEquals(2, result.fetched());
        assertEquals(Optional.of(NOW), profiles.fetchedAt(coated), "the profile belongs to the BSE instrument");
        assertTrue(profiles.fetchedAt(instruments.findOrCreate("NOCODE", "BSE", "CASH")).isEmpty());
    }

    @Test
    @DisplayName("once read, a BSE-only listing rotates with the rest and is not asked again before they are")
    void bseOnlyRotates() {
        id("AAA");
        instruments.findOrCreate("ACTIVE", "BSE", "CASH");
        java.util.function.Function<String, String> codes = java.util.Map.of("ACTIVE", "541144")::get;

        bseService(clockAt(NOW), codes).sweep(List.of(), 1);
        bseService(clockAt(NOW + 3_600), codes).sweep(List.of(), 1);
        bseService(clockAt(NOW + 7_200), codes).sweep(List.of(), 1);

        assertEquals(List.of("AAA", "541144", "AAA"), asked, "each once before either is asked again");
    }

    @Test
    @DisplayName("a sweep needs a page budget of at least one: zero does not mean the whole market")
    void budgetMustBePositive() {
        id("AAA");

        assertThrows(IllegalArgumentException.class, () -> service(clockAt(NOW)).sweep(List.of(), 0));
        assertThrows(IllegalArgumentException.class, () -> service(clockAt(NOW)).sweep(List.of(), -5));
        assertTrue(asked.isEmpty());
    }

    private interface ProfileSource {
        Optional<CompanyProfile> profile(String symbol);
    }

    private static Clock clockAt(long epochSecond) {
        return Clock.fixed(Instant.ofEpochSecond(epochSecond), ZoneOffset.UTC);
    }

    private CompanyProfileService service(Clock clock) {
        return service(clock, symbol -> Optional.of(welspun));
    }

    private CompanyProfileService service(Clock clock, ProfileSource source) {
        CompanyFundamentalsClient client = new CompanyFundamentalsClient() {
            @Override
            public Optional<CompanyFundamentals> fetch(String symbol) {
                return Optional.empty();
            }

            @Override
            public Optional<CompanyProfile> fetchProfile(String symbol) {
                asked.add(symbol);
                return source.profile(symbol);
            }
        };
        return new CompanyProfileService(client, profiles, instruments, clock, "NSE", "CASH");
    }

    private CompanyProfileService bseService(Clock clock, java.util.function.Function<String, String> codes) {
        CompanyFundamentalsClient client = new CompanyFundamentalsClient() {
            @Override
            public Optional<CompanyFundamentals> fetch(String symbol) {
                return Optional.empty();
            }

            @Override
            public Optional<CompanyProfile> fetchProfile(String symbol) {
                asked.add(symbol);
                return Optional.of(welspun);
            }
        };
        return new CompanyProfileService(client, profiles, instruments, clock, "NSE", "CASH", codes);
    }

    private long id(String symbol) {
        return instruments.findOrCreate(symbol, "NSE", "CASH");
    }
}
