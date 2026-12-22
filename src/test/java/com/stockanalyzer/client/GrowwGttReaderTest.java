package com.stockanalyzer.client;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Groww's GTT list, in the shape the live API returns it (field names as listed; values made up). */
class GrowwGttReaderTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 3, 10, 12, 0);

    private HttpServer server;
    private final List<Map<String, String>> asked = new ArrayList<>();
    private final List<String> methods = new ArrayList<>();
    private int tokens;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private static String gtt(String id, String symbol, String direction, String side, String trigger, String price) {
        return """
                {"smart_order_id":"%s","trading_symbol":"%s","exchange":"NSE","quantity":25,"product_type":"CNC",
                 "duration":"DAY","status":"ACTIVE","created_at":"2026-03-02T10:00:00+05:30",
                 "expire_at":"2027-03-02T10:00:00","triggered_at":null,"updated_at":"2026-03-02T10:00:00+05:30",
                 "order":{"price":%s,"orderType":"LIMIT","transactionType":"%s"},"is_cancellation_allowed":true,
                 "is_modification_allowed":true,"ltp":null,"trigger_direction":"%s","trigger_price":"%s",
                 "segment":"CASH","smart_order_type":"GTT"}""".formatted(id, symbol, price, side, direction, trigger);
    }

    private static String page(List<String> orders) {
        return "{\"status\":\"SUCCESS\",\"payload\":{\"orders\":[" + String.join(",", orders) + "]}}";
    }

    private GrowwGttReader reader(Function<Map<String, String>, String> answer) throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/order-advance/list", exchange -> {
            Map<String, String> query = query(exchange);
            asked.add(query);
            methods.add(exchange.getRequestMethod());
            String body = answer.apply(query);
            int status = body.startsWith("{\"status\":\"FAILURE\"") ? 401 : 200;
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        return new GrowwGttReader(HttpClient.newHttpClient(), () -> "token",
                "http://localhost:" + server.getAddress().getPort(), () -> tokens++, () -> NOW);
    }

    private static Map<String, String> query(HttpExchange exchange) {
        Map<String, String> query = new HashMap<>();
        for (String pair : exchange.getRequestURI().getRawQuery().split("&")) {
            String[] kv = pair.split("=", 2);
            query.put(kv[0], URLDecoder.decode(kv.length > 1 ? kv[1] : "", StandardCharsets.UTF_8));
        }
        return query;
    }

    @Test
    @DisplayName("walks back a year in windows of 28 days, active cash GTTs only, and reads each once")
    void windows() throws Exception {
        GttReader reader = reader(query -> {
            String start = query.get("start_date_time");
            if (start.equals("2026-02-11T00:00:00")) {
                return page(List.of(gtt("gtt_a", "acme", "DOWN", "SELL", "810.00", "\"805.95\""),
                        gtt("gtt_b", "BOLT", "UP", "BUY", "120.5", "null")));
            }
            if (start.equals("2026-01-14T00:00:00")) {
                // A GTT on a window's edge comes again in the next: read once.
                return page(List.of(gtt("gtt_a", "ACME", "DOWN", "SELL", "810.00", "\"805.95\"")));
            }
            return page(List.of());
        });
        List<GttReader.Gtt> gtts = reader.activeGtts();

        assertEquals(GrowwGttReader.WINDOWS, asked.size(), "one page a window, none of them full");
        assertEquals(GrowwGttReader.WINDOWS, tokens, "every request waits its turn at the limiter");
        assertTrue(methods.stream().allMatch("GET"::equals), "reads only");
        for (Map<String, String> query : asked) {
            assertEquals("CASH", query.get("segment"));
            assertEquals("GTT", query.get("smart_order_type"));
            assertEquals("ACTIVE", query.get("status"));
            assertEquals("50", query.get("page_size"));
            Duration span = Duration.between(LocalDateTime.parse(query.get("start_date_time")),
                    LocalDateTime.parse(query.get("end_date_time")));
            assertEquals(Duration.ofDays(28), span, "Groww turns down a window over a month");
        }
        assertEquals("2026-03-11T00:00:00", asked.getFirst().get("end_date_time"), "up to the end of today");

        assertEquals(2, gtts.size());
        GttReader.Gtt stop = gtts.getFirst();
        assertEquals("gtt_a", stop.id());
        assertEquals("ACME", stop.symbol());
        assertEquals("NSE", stop.exchange());
        assertEquals(25, stop.quantity());
        assertEquals(new BigDecimal("810.00"), stop.triggerPrice());
        assertEquals("DOWN", stop.triggerDirection());
        assertEquals("SELL", stop.transactionType());
        assertEquals("LIMIT", stop.orderType());
        assertEquals(new BigDecimal("805.95"), stop.limitPrice());
        assertEquals("2027-03-02T10:00:00", stop.expireAt());
        assertEquals(null, gtts.get(1).limitPrice(), "a market order has no price");
    }

    @Test
    @DisplayName("a full page is followed by the next")
    void pages() throws Exception {
        List<String> full = new ArrayList<>();
        for (int i = 0; i < GrowwGttReader.PAGE_SIZE; i++) {
            full.add(gtt("gtt_" + i, "ACME", "DOWN", "SELL", "800", "\"796\""));
        }
        GttReader reader = reader(query -> query.get("start_date_time").equals("2026-02-11T00:00:00")
                && query.get("page").equals("0") ? page(full) : page(List.of()));
        assertEquals(GrowwGttReader.PAGE_SIZE, reader.activeGtts().size());
        assertEquals(GrowwGttReader.WINDOWS + 1, asked.size());
        assertEquals("1", asked.get(1).get("page"));
    }

    @Test
    @DisplayName("Groww's refusal fails the reading, with its message")
    void refused() throws Exception {
        GttReader reader = reader(query ->
                "{\"status\":\"FAILURE\",\"error\":{\"code\":\"GA005\",\"message\":\"Not allowed\"}}");
        GrowwApiException e = assertThrows(GrowwApiException.class, reader::activeGtts);
        assertTrue(e.getMessage().contains("401") && e.getMessage().contains("GA005"), e.getMessage());
    }
}
