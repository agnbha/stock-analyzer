package com.stockanalyzer.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.stockanalyzer.auth.GrowwAuthenticator;
import com.stockanalyzer.util.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

/**
 * Last traded prices for many stocks at once, from Groww's {@code GET /v1/live-data/ltp}, which takes up to 50
 * instruments a call, named exchange and symbol together ({@code NSE_RELIANCE}, {@code BSE_GEMSPIN}).
 *
 * <p>Groww meters its live-data calls (quotes, last prices, OHLC) apart from the candles the live monitor reads, at 10 a
 * second and 300 a minute for the account, so this client takes its own limiter and leaves the monitor's alone. A stock
 * the answer leaves out (BSE leaves out ones that have not traded lately) simply has no price.
 */
public final class GrowwLastPriceClient {

    /** The most instruments Groww takes in one call. */
    public static final int BATCH = 50;

    private final HttpClient httpClient;
    private final GrowwAuthenticator authenticator;
    private final String baseUrl;
    private final String segment;
    private final RateLimiter rateLimiter;

    public GrowwLastPriceClient(HttpClient httpClient, GrowwAuthenticator authenticator, String baseUrl,
                                String segment, RateLimiter rateLimiter) {
        this.httpClient = httpClient;
        this.authenticator = authenticator;
        this.baseUrl = baseUrl;
        this.segment = segment;
        this.rateLimiter = rateLimiter;
    }

    /**
     * @param exchangeSymbols exchange and symbol joined by an underscore, as Groww names them
     * @return the last price of each one Groww priced, by the same name
     * @throws GrowwApiException when a call fails: a reading with a batch missing would count part of the market
     */
    public Map<String, Double> lastPrices(List<String> exchangeSymbols) {
        Map<String, Double> prices = new HashMap<>();
        for (int start = 0; start < exchangeSymbols.size(); start += BATCH) {
            StringJoiner joined = new StringJoiner(",");
            exchangeSymbols.subList(start, Math.min(start + BATCH, exchangeSymbols.size()))
                    .forEach(name -> joined.add(URLEncoder.encode(name, StandardCharsets.UTF_8)));
            JsonNode payload = get("/live-data/ltp?segment=" + segment + "&exchange_symbols=" + joined);
            payload.properties().forEach(entry -> {
                if (entry.getValue().isNumber() && entry.getValue().asDouble() > 0) {
                    prices.put(entry.getKey(), entry.getValue().asDouble());
                }
            });
        }
        return prices;
    }

    private JsonNode get(String path) {
        rateLimiter.acquire();
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(20))
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + authenticator.getAccessToken())
                .header("X-API-VERSION", "1.0")
                .GET()
                .build();
        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new GrowwApiException("Could not reach Groww for last prices: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GrowwApiException("Interrupted while reading last prices", e);
        }
        if (response.statusCode() != 200) {
            throw new GrowwApiException("Groww answered HTTP " + response.statusCode() + " for last prices",
                    response.statusCode());
        }
        try {
            JsonNode body = JsonMapper.INSTANCE.readTree(response.body());
            JsonNode payload = body.path("payload");
            if (!"SUCCESS".equalsIgnoreCase(body.path("status").asText("SUCCESS")) || !payload.isObject()) {
                throw new GrowwApiException("Groww's last prices came back without prices: " + body.path("status").asText());
            }
            return payload;
        } catch (IOException e) {
            throw new GrowwApiException("Groww's last prices were not JSON", e);
        }
    }
}
