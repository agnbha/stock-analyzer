package com.stockanalyzer.canslim;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.YearMonth;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Reads fundamentals from screener.in's public company pages. No account is
 * needed for these - unlike query results - and robots.txt allows
 * {@code /company/<SYMBOL>/}; it asks crawlers to stay off search, sort and
 * page parameters, which this never uses.
 *
 * <p>Pages are fetched one at a time, {@code minIntervalMillis} apart, and the
 * caller caches what comes back: the numbers change when a company reports a
 * quarter, so a page is read again only when that may have happened
 * ({@link FundamentalsRefreshPolicy}), not on a timer.
 */
public final class ScreenerCompanyClient implements CompanyFundamentalsClient {

    private static final Logger log = LoggerFactory.getLogger(ScreenerCompanyClient.class);

    /**
     * A consolidated page whose latest results are older than this many months is taken for one the company has
     * stopped filing (it last had a subsidiary years ago), and the standalone page is read as well. Nine months
     * leaves room for a quarter filed late.
     */
    static final int STALE_AFTER_MONTHS = 9;

    private final HttpClient httpClient;
    private final String baseUrl;
    private final long minIntervalMillis;
    private final long rateLimitBackoffMillis;
    private final Clock clock;
    private long lastRequestAt;

    /**
     * @param minIntervalMillis      the least time between two page reads. screener.in answers a burst of
     *                               about seven quick reads with HTTP 429 and then admits roughly one every
     *                               ten seconds, so this is not a courtesy: faster than that, the answer is no
     * @param rateLimitBackoffMillis how long to wait before asking again after a 429 (its Retry-After, when
     *                               it gives one, wins); the second 429 in a row stops the run
     */
    public ScreenerCompanyClient(HttpClient httpClient, String baseUrl, long minIntervalMillis,
                                 long rateLimitBackoffMillis) {
        this(httpClient, baseUrl, minIntervalMillis, rateLimitBackoffMillis, Clock.systemUTC());
    }

    ScreenerCompanyClient(HttpClient httpClient, String baseUrl, long minIntervalMillis, long rateLimitBackoffMillis,
                          Clock clock) {
        this.clock = clock;
        this.httpClient = httpClient;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.minIntervalMillis = minIntervalMillis;
        this.rateLimitBackoffMillis = rateLimitBackoffMillis;
    }

    /**
     * The consolidated statements first, as screener does for any company that
     * has them, then the standalone ones for a company that does not, or whose
     * consolidated ones stopped years ago ({@link #STALE_AFTER_MONTHS}).
     */
    @Override
    public Optional<CompanyFundamentals> fetch(String symbol) {
        return latest(symbol, ScreenerCompanyParser::fundamentals,
                fundamentals -> fundamentals.ratios().containsKey(ScreenerRatios.QTR_PROFIT_GROWTH)
                        || fundamentals.ratios().containsKey(ScreenerRatios.PROFIT_GROWTH_3Y),
                CompanyFundamentals::resultsQuarter, "growth figures");
    }

    /**
     * The company profile from the same pages: consolidated first, then standalone. A page that has the
     * company but nothing in it (an ETF) is skipped like a missing one, and a consolidated page whose results
     * stopped years ago gives way to a standalone one with later results.
     */
    @Override
    public Optional<CompanyProfile> fetchProfile(String symbol) {
        return latest(symbol, ScreenerCompanyParser::profile, profile -> !profile.isEmpty(),
                CompanyProfile::resultsQuarter, "profile figures");
    }

    /**
     * The consolidated page's reading when it has the figures and recent results; otherwise the standalone page's
     * too, keeping whichever has the later results (the consolidated on a tie). A company that stopped filing
     * consolidated results, its subsidiary sold or merged years ago, keeps that old page on screener.in: read alone, it
     * would show results from years back.
     */
    private <T> Optional<T> latest(String symbol, Function<String, T> parse, Predicate<T> usable,
                                   Function<T, YearMonth> quarterOf, String figures) {
        String encoded = URLEncoder.encode(symbol, StandardCharsets.UTF_8);
        T kept = null;
        for (String path : new String[]{"/company/" + encoded + "/consolidated/", "/company/" + encoded + "/"}) {
            String html = get(baseUrl + path, symbol);
            if (html == null) {
                continue;
            }
            T found = parse.apply(html);
            if (!usable.test(found)) {
                log.debug("{}{} carried no {}", symbol, path, figures);
                continue;
            }
            if (kept == null) {
                kept = found;
            } else if (later(quarterOf.apply(found), quarterOf.apply(kept))) {
                log.info("{}: screener.in's consolidated results end at {}; the standalone ones, to {}, are kept",
                        symbol, quarterOf.apply(kept), quarterOf.apply(found));
                kept = found;
            }
            if (!stale(quarterOf.apply(kept))) {
                break;
            }
        }
        return Optional.ofNullable(kept);
    }

    /** Results older than {@link #STALE_AFTER_MONTHS}, or none at all. */
    boolean stale(YearMonth resultsQuarter) {
        return resultsQuarter == null || resultsQuarter.isBefore(YearMonth.now(clock).minusMonths(STALE_AFTER_MONTHS));
    }

    private static boolean later(YearMonth candidate, YearMonth kept) {
        return candidate != null && (kept == null || candidate.isAfter(kept));
    }

    /**
     * screener.in's AI summary of one earnings call, from the address its company page gives the call's "AI Summary"
     * button ({@link CompanyProfile.Concall#summaryUrl()}), read with the signed-in session: signed out, screener.in
     * redirects to its login page. Each read counts against the account's allowance (ten in thirty days on a free
     * account), so it is read only when asked for, and never again on a 429.
     *
     * @param sessionId the browser's {@code sessionid} cookie, or the whole cookie header
     */
    public String concallSummary(String path, String sessionId) {
        String cookie = ScreenerInClient.cookieHeader(sessionId);
        if (cookie == null) {
            throw new ScreenerException("No screener.in session configured: sign in at https://www.screener.in in a "
                    + "browser, copy the 'sessionid' cookie, and set SCREENER_SESSION_ID.", true);
        }
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + (path.startsWith("/") ? path : "/" + path)))
                .timeout(Duration.ofSeconds(30))
                .header("Accept", "text/html")
                .header("X-Requested-With", "XMLHttpRequest")
                .header("Cookie", cookie)
                .header("User-Agent", "stock-analyzer/1.0 (personal CAN SLIM scan)")
                .GET()
                .build();
        HttpResponse<String> response;
        try {
            pace();
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ScreenerException("Interrupted while reading a concall summary from screener.in", e);
        } catch (Exception e) {
            throw new ScreenerException("Could not reach screener.in for a concall summary: " + e.getMessage(), e);
        }
        int status = response.statusCode();
        String location = response.headers().firstValue("Location").orElse("");
        if (status / 100 == 3 && (location.contains("/login") || location.contains("/register"))
                || status == 401 || status == 403) {
            throw new ScreenerException("screener.in did not accept the session for the summary (HTTP " + status
                    + "): the 'sessionid' cookie has expired or is wrong. Sign in again in a browser and update "
                    + "SCREENER_SESSION_ID.", true);
        }
        if (status == 429) {
            throw new ScreenerException("screener.in is rate limiting (HTTP 429); try the summary again in a minute",
                    false);
        }
        if (status / 100 != 2 || !response.body().contains("<article")) {
            throw new ScreenerException("screener.in answered HTTP " + status + " without a summary for " + path,
                    false);
        }
        return response.body();
    }

    /** The page body, or null when the page does not exist. */
    private String get(String url, String symbol) {
        return get(url, symbol, false);
    }

    /** A redirect's target when it is a company page of this site (a path or this site's own address), else null. */
    private static String companyPage(String location) {
        String path = location.replaceFirst("^https?://[^/]*", "");
        return path.startsWith("/company/") && !path.contains("..") ? path : null;
    }

    private String get(String url, String symbol, boolean redirected) {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("Accept", "text/html")
                .header("User-Agent", "stock-analyzer/1.0 (personal CAN SLIM scan)")
                .GET()
                .build();
        HttpResponse<String> response;
        try {
            pace();
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 429) {
                long wait = response.headers().firstValue("Retry-After").map(ScreenerCompanyClient::seconds)
                        .map(seconds -> Math.max(seconds * 1000, rateLimitBackoffMillis))
                        .orElse(rateLimitBackoffMillis);
                log.info("screener.in asked for a pause (HTTP 429); waiting {} s before asking for {} again",
                        wait / 1000, symbol);
                Thread.sleep(wait);
                pace();
                response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ScreenerException("Interrupted while reading screener.in for " + symbol, e);
        } catch (Exception e) {
            throw new ScreenerException("Could not reach screener.in for " + symbol + ": " + e.getMessage(), e);
        }
        int status = response.statusCode();
        // A BSE scrip code is answered with a redirect to the company's page under its symbol when it has one: follow
        // that, once, and only to another company page on this site.
        if (status / 100 == 3 && !redirected && symbol.chars().allMatch(Character::isDigit)) {
            String target = response.headers().firstValue("Location").map(ScreenerCompanyClient::companyPage)
                    .orElse(null);
            if (target != null) {
                return get(baseUrl + target, symbol, true);
            }
        }
        if (status == 404 || status / 100 == 3) {
            return null;
        }
        if (status == 429) {
            throw new ScreenerException("screener.in is still rate limiting (HTTP 429) after a pause - stopping "
                    + "rather than asking again; the rest will be fetched on a later run", false);
        }
        if (status / 100 != 2) {
            throw new ScreenerException("screener.in answered HTTP " + status + " for " + symbol, false);
        }
        return response.body();
    }

    private static long seconds(String retryAfter) {
        try {
            return Long.parseLong(retryAfter.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private synchronized void pace() throws InterruptedException {
        long wait = lastRequestAt + minIntervalMillis - System.currentTimeMillis();
        if (wait > 0) {
            Thread.sleep(wait);
        }
        lastRequestAt = System.currentTimeMillis();
    }
}
