package com.stockanalyzer.client;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Groww's last prices, many stocks a call, against a local stand-in for the API. The prices are invented. */
class GrowwLastPriceClientTest {

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("fifty stocks a call, names encoded, each priced stock by its name; no price or zero is no price")
    void batches() throws IOException {
        List<List<String>> asked = new CopyOnWriteArrayList<>();
        AtomicInteger limited = new AtomicInteger();
        serve(200, asked, names -> {
            StringBuilder body = new StringBuilder("{\"status\":\"SUCCESS\",\"payload\":{");
            List<String> priced = new ArrayList<>();
            for (String name : names) {
                if (name.equals("NSE_QUIET")) {
                    priced.add("\"" + name + "\":0");
                } else if (!name.equals("BSE_GONE")) {
                    priced.add("\"" + name + "\":" + (100 + names.indexOf(name)) + ".5");
                }
            }
            return body.append(String.join(",", priced)).append("}}").toString();
        });
        List<String> names = new ArrayList<>();
        for (int i = 0; i < 117; i++) {
            names.add("NSE_S" + i);
        }
        names.addAll(List.of("NSE_J&KBANK", "NSE_BAJAJ-AUTO", "NSE_QUIET", "BSE_GONE"));

        Map<String, Double> prices = client(() -> limited.incrementAndGet()).lastPrices(names);

        assertEquals(List.of(50, 50, 21), asked.stream().map(List::size).toList(), "121 names in three calls");
        assertEquals(3, limited.get(), "each call waits its turn at the live-data limiter");
        assertTrue(asked.get(2).contains("NSE_J&KBANK"), "an ampersand reaches Groww as part of the name");
        assertEquals(119, prices.size(), "every name but the one priced at zero and the one left out");
        assertEquals(100.5, prices.get("NSE_S0"));
        assertEquals(117.5, prices.get("NSE_J&KBANK"));
    }

    @Test
    @DisplayName("a call that fails fails the reading: part of the market would read as the whole")
    void failure() throws IOException {
        serve(429, new CopyOnWriteArrayList<>(), names -> "{\"status\":\"FAILURE\"}");

        GrowwApiException e = assertThrows(GrowwApiException.class,
                () -> client(() -> { }).lastPrices(List.of("NSE_A", "NSE_B")));
        assertEquals(429, e.statusCode());
    }

    private GrowwLastPriceClient client(RateLimiter limiter) {
        return new GrowwLastPriceClient(HttpClient.newHttpClient(), () -> "token-1",
                "http://localhost:" + server.getAddress().getPort() + "/v1", "CASH", limiter);
    }

    private void serve(int status, List<List<String>> asked,
                       java.util.function.Function<List<String>, String> answer) throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/v1/live-data/ltp", exchange -> {
            assertEquals("Bearer token-1", exchange.getRequestHeaders().getFirst("Authorization"));
            String query = exchange.getRequestURI().getRawQuery();
            List<String> names = new ArrayList<>();
            for (String pair : query.split("&")) {
                String[] kv = pair.split("=", 2);
                if (kv[0].equals("exchange_symbols")) {
                    for (String name : kv[1].split(",")) {
                        names.add(URLDecoder.decode(name, StandardCharsets.UTF_8));
                    }
                } else {
                    assertEquals("segment=CASH", pair);
                }
            }
            asked.add(names);
            byte[] bytes = answer.apply(names).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
    }
}
