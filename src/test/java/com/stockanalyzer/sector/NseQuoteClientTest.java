package com.stockanalyzer.sector;

import com.stockanalyzer.sector.NseQuoteClient.Classification;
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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** NSE's quote data, against a local stand-in answering the way NSE's site does. The companies are made up. */
class NseQuoteClientTest {

    private HttpServer server;
    private final List<Map<String, String>> asked = new CopyOnWriteArrayList<>();
    private final List<String> agents = new CopyOnWriteArrayList<>();

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private static String answer(String sector, String basicIndustry) {
        return """
                {"equityResponse":[{"metaData":{"series":"EQ"},"secInfo":{"secStatus":"Listed",
                 "pdSectorInd":"NIFTY 500                                         ","basicIndustry":"%s",
                 "macro":"Industrials","sector":"%s","industryInfo":"Industrial  Manufacturing"}}]}"""
                .formatted(basicIndustry, sector);
    }

    @Test
    @DisplayName("the four levels NSE files a company under, asked under its series, the name encoded")
    void classification() throws IOException {
        serve(query -> new Reply(200, answer("Capital Goods ", "Industrial Products")));

        Optional<Classification> got = client().classification("M&MTEST", "BE");

        assertEquals(Optional.of(new Classification("Industrials", "Capital Goods", "Industrial Manufacturing",
                "Industrial Products")), got, "trimmed, and runs of spaces made one");
        assertEquals(Map.of("functionName", "getSymbolData", "marketType", "N", "series", "BE", "symbol", "M&MTEST"),
                asked.getFirst());
        assertEquals("stock-analyzer/1.0", agents.getFirst(), "NSE's site turns away the default names");
    }

    @Test
    @DisplayName("nothing to file: asked under the wrong series, an unknown symbol, or no sector given")
    void none() throws IOException {
        serve(query -> switch (query.get("symbol")) {
            case "WRONGSERIES" -> new Reply(200, "{\"equityResponse\":[{\"orderBook\":null,\"secInfo\":null}]}");
            case "UNKNOWN" -> new Reply(404, "{\"error\":\"Not found\"}");
            default -> new Reply(200, answer("-", ""));
        });

        assertEquals(Optional.empty(), client().classification("WRONGSERIES", "EQ"));
        assertEquals(Optional.empty(), client().classification("UNKNOWN", "EQ"));
        assertEquals(Optional.empty(), client().classification("NOSECTOR", "EQ"));
    }

    @Test
    @DisplayName("a refusal is a reason to slow down, not an answer about the stock")
    void refused() throws IOException {
        serve(query -> new Reply(403, "<HTML><HEAD><TITLE>Access Denied</TITLE></HEAD></HTML>"));

        NseQuoteClient.RefusedException e = assertThrows(NseQuoteClient.RefusedException.class,
                () -> client().classification("ANY", "EQ"));
        assertEquals(403, e.status());
        assertTrue(e.getMessage().contains("403"));
    }

    private record Reply(int status, String body) {
    }

    private NseQuoteClient client() {
        return new NseQuoteClient(HttpClient.newHttpClient(),
                "http://localhost:" + server.getAddress().getPort() + "/api/NextApi/apiClient/GetQuoteApi");
    }

    private void serve(Function<Map<String, String>, Reply> reply) throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/api/NextApi/apiClient/GetQuoteApi", exchange -> {
            Map<String, String> query = new java.util.LinkedHashMap<>();
            for (String pair : exchange.getRequestURI().getRawQuery().split("&")) {
                String[] kv = pair.split("=", 2);
                query.put(kv[0], URLDecoder.decode(kv[1], StandardCharsets.UTF_8));
            }
            asked.add(query);
            agents.add(exchange.getRequestHeaders().getFirst("User-Agent"));
            Reply r = reply.apply(query);
            byte[] bytes = r.body().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(r.status(), bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
    }
}
