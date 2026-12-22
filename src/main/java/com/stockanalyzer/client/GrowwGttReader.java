package com.stockanalyzer.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.stockanalyzer.auth.GrowwAuthenticator;
import com.stockanalyzer.util.JsonMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * An account's active GTTs from Groww: {@code GET /v1/order-advance/list}, a read that needs no registered IP (making
 * or changing a GTT through the API does, so this never tries).
 *
 * <p>The list takes a window of creation times no longer than a month, and a GTT lives a year, so the reading walks back
 * a year in 28-day windows, each a page of up to 50 at a time.
 */
public final class GrowwGttReader implements GttReader {

    static final int WINDOW_DAYS = 28;
    static final int WINDOWS = 14;
    static final int PAGE_SIZE = 50;
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    private final HttpClient httpClient;
    private final GrowwAuthenticator authenticator;
    private final String baseUrl;
    private final RateLimiter rateLimiter;
    private final Supplier<LocalDateTime> now;

    /**
     * @param baseUrl Groww's API with its version, as {@code groww.base.url} gives it (https://api.groww.in/v1)
     * @param now     the time in India now: the windows are in Groww's local time
     */
    public GrowwGttReader(HttpClient httpClient, GrowwAuthenticator authenticator, String baseUrl,
                          RateLimiter rateLimiter, Supplier<LocalDateTime> now) {
        this.httpClient = httpClient;
        this.authenticator = authenticator;
        this.baseUrl = baseUrl;
        this.rateLimiter = rateLimiter;
        this.now = now;
    }

    @Override
    public List<Gtt> activeGtts() {
        Map<String, Gtt> found = new LinkedHashMap<>();
        LocalDateTime end = now.get().toLocalDate().plusDays(1).atStartOfDay();
        for (int window = 0; window < WINDOWS; window++) {
            LocalDateTime start = end.minusDays(WINDOW_DAYS);
            for (int page = 0; ; page++) {
                JsonNode orders = get("/order-advance/list?segment=CASH&smart_order_type=GTT&status=ACTIVE&page=" + page
                        + "&page_size=" + PAGE_SIZE + "&start_date_time=" + STAMP.format(start)
                        + "&end_date_time=" + STAMP.format(end)).path("orders");
                if (!orders.isArray()) {
                    break;
                }
                for (JsonNode order : orders) {
                    Gtt gtt = parse(order);
                    if (gtt != null) {
                        found.putIfAbsent(gtt.id(), gtt);
                    }
                }
                if (orders.size() < PAGE_SIZE) {
                    break;
                }
            }
            end = start;
        }
        return List.copyOf(found.values());
    }

    /** One listed GTT; null for one without an id, a symbol or a trigger, or not of the GTT kind or not active. */
    static Gtt parse(JsonNode order) {
        String id = text(order, "smart_order_id");
        String symbol = text(order, "trading_symbol");
        BigDecimal trigger = decimal(order.path("trigger_price"));
        if (id == null || symbol == null || trigger == null) {
            return null;
        }
        String kind = text(order, "smart_order_type");
        String status = text(order, "status");
        if ((kind != null && !kind.equalsIgnoreCase("GTT")) || (status != null && !status.equalsIgnoreCase("ACTIVE"))) {
            return null;
        }
        JsonNode leg = order.path("order");
        // The list spells the order's fields in camel case, the create and modify bodies in snake case: read either.
        String side = firstText(leg, "transactionType", "transaction_type");
        String type = firstText(leg, "orderType", "order_type");
        return new Gtt(id, symbol.toUpperCase(), text(order, "exchange"), order.path("quantity").asInt(0), trigger,
                upper(text(order, "trigger_direction")), upper(side), upper(type), decimal(leg.path("price")),
                text(order, "created_at"), text(order, "updated_at"), text(order, "expire_at"));
    }

    private JsonNode get(String pathAndQuery) {
        rateLimiter.acquire();
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + pathAndQuery))
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + authenticator.getAccessToken())
                .header("X-API-VERSION", "1.0")
                .GET()
                .build();
        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GrowwApiException("Interrupted while reading GTTs from Groww", e);
        } catch (Exception e) {
            throw new GrowwApiException("Failed to reach Groww's GTT list", e);
        }
        if (response.statusCode() / 100 != 2) {
            throw new GrowwApiException("Groww's GTT list failed with status " + response.statusCode() + ": "
                    + abbreviate(response.body()), response.statusCode());
        }
        JsonNode root;
        try {
            root = JsonMapper.INSTANCE.readTree(response.body());
        } catch (Exception e) {
            throw new GrowwApiException("Unparseable GTT list: " + abbreviate(response.body()), e);
        }
        if (!"SUCCESS".equalsIgnoreCase(root.path("status").asText())) {
            throw new GrowwApiException("Groww's GTT list did not succeed: " + abbreviate(response.body()));
        }
        return root.path("payload");
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        String text = value.asText().strip();
        return text.isEmpty() ? null : text;
    }

    private static String firstText(JsonNode node, String... fields) {
        for (String field : fields) {
            String text = text(node, field);
            if (text != null) {
                return text;
            }
        }
        return null;
    }

    private static String upper(String text) {
        return text == null ? null : text.toUpperCase();
    }

    private static BigDecimal decimal(JsonNode value) {
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        try {
            String text = value.asText().strip();
            return text.isEmpty() ? null : new BigDecimal(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String abbreviate(String body) {
        if (body == null) {
            return "<empty>";
        }
        return body.length() <= 300 ? body : body.substring(0, 300) + "...";
    }
}
