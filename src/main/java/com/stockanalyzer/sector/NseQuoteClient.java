package com.stockanalyzer.sector;

import com.fasterxml.jackson.databind.JsonNode;
import com.stockanalyzer.util.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;

/**
 * A stock's industry classification from NSE's quote page: the data the page at
 * {@code nseindia.in/get-quote/equity/<SYMBOL>/<Company-Name>} loads for itself ({@code GetQuoteApi}, function
 * {@code getSymbolData}), whose {@code secInfo} names the four levels NSE files every listed company under: macro-economic
 * sector, sector (the 22 NSDL reports FPI investment by), industry and basic industry.
 *
 * <p>NSE answers a stock only under the series it trades in (EQ, BE, BZ); asked under another it gives an empty answer.
 * Its site refuses the default names HTTP libraries send, so requests carry the app's own name, as the other NSE
 * clients' do. NSE publishes no rate limit for its site; {@link IndustryRefresh} paces the calls.
 */
public final class NseQuoteClient {

    /** NSE's four levels for one company; any may be null when NSE leaves it out. */
    public record Classification(String macro, String sector, String industry, String basicIndustry) {
    }

    /** NSE refused the request or could not be reached: a reason to slow down, not a fact about the stock. */
    public static final class RefusedException extends RuntimeException {
        private final int status;

        RefusedException(String message, int status, Throwable cause) {
            super(message, cause);
            this.status = status;
        }

        /** The HTTP status NSE answered, or 0 when it could not be reached. */
        public int status() {
            return status;
        }
    }

    private final HttpClient httpClient;
    private final String url;

    /** @param url NSE's {@code GetQuoteApi} address, {@code https://www.nseindia.in/api/NextApi/apiClient/GetQuoteApi} */
    public NseQuoteClient(HttpClient httpClient, String url) {
        this.httpClient = httpClient;
        this.url = url;
    }

    /**
     * @param series the NSE series the stock trades in (EQ, BE, BZ)
     * @return the stock's classification, or empty when NSE has none for it under that series (an unknown symbol, or a
     *         listing it files under no sector)
     * @throws RefusedException when NSE refuses or cannot be reached
     */
    public Optional<Classification> classification(String symbol, String series) {
        String address = url + "?functionName=getSymbolData&marketType=N&series="
                + URLEncoder.encode(series, StandardCharsets.UTF_8) + "&symbol="
                + URLEncoder.encode(symbol, StandardCharsets.UTF_8);
        HttpResponse<String> response;
        try {
            response = httpClient.send(HttpRequest.newBuilder(URI.create(address))
                    .version(HttpClient.Version.HTTP_1_1)
                    .timeout(Duration.ofSeconds(30))
                    .header("Accept", "application/json")
                    .header("User-Agent", "stock-analyzer/1.0")
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new RefusedException("could not reach NSE's quote data: " + e.getMessage(), 0, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RefusedException("interrupted while reading NSE's quote data", 0, e);
        }
        if (response.statusCode() == 404) {
            return Optional.empty();
        }
        if (response.statusCode() != 200) {
            throw new RefusedException("NSE's quote data answered HTTP " + response.statusCode() + " for " + symbol,
                    response.statusCode(), null);
        }
        return parse(response.body());
    }

    /** The classification in a {@code getSymbolData} answer, or empty when it carries none. */
    static Optional<Classification> parse(String body) {
        JsonNode root;
        try {
            root = JsonMapper.INSTANCE.readTree(body);
        } catch (IOException e) {
            throw new RefusedException("NSE's quote data was not JSON", 200, e);
        }
        JsonNode info = root.path("equityResponse").path(0).path("secInfo");
        Classification classification = new Classification(text(info, "macro"), text(info, "sector"),
                text(info, "industryInfo"), text(info, "basicIndustry"));
        if (classification.sector() == null && classification.basicIndustry() == null) {
            return Optional.empty();
        }
        return Optional.of(classification);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (!value.isTextual() || value.asText().isBlank() || value.asText().trim().equals("-")) {
            return null;
        }
        return value.asText().trim().replaceAll("\\s+", " ");
    }
}
