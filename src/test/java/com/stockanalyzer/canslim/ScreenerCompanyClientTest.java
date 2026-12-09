package com.stockanalyzer.canslim;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScreenerCompanyClientTest {

    private static final String PAGE = """
            <section id="quarters"><table>
            <tr><th></th><th>Jun 2025</th><th>Sep 2025</th><th>Dec 2025</th><th>Mar 2026</th><th>Jun 2026</th></tr>
            <tr><td>Net Profit&nbsp;+</td><td>100</td><td>110</td><td>120</td><td>130</td><td>150</td></tr>
            </table></section>""";

    private HttpServer server;
    private final List<String> requested = new CopyOnWriteArrayList<>();

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private ScreenerCompanyClient client() {
        return new ScreenerCompanyClient(HttpClient.newHttpClient(),
                "http://localhost:" + server.getAddress().getPort(), 0, 0);
    }

    private void serve(java.util.function.Function<String, Integer> statusFor) throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/company/", exchange -> {
            String path = exchange.getRequestURI().getRawPath();
            requested.add(path);
            int status = statusFor.apply(path);
            respond(exchange, status, status == 200 ? PAGE : "");
        });
        server.start();
    }

    @Test
    @DisplayName("reads the consolidated page, encoding the symbol")
    void consolidatedFirst() throws IOException {
        serve(path -> 200);

        Optional<CompanyFundamentals> found = client().fetch("M&M");

        assertEquals(List.of("/company/M%26M/consolidated/"), requested);
        assertEquals(50.0, found.orElseThrow().ratios().get(ScreenerRatios.QTR_PROFIT_GROWTH), 1e-9);
    }

    @Test
    @DisplayName("a profile skips a consolidated page that is blank and reads the standalone one")
    void profileFallsBackFromABlankConsolidatedPage() throws IOException {
        String blank = resource("/screener/company-sbilife-consolidated.html");
        String full = resource("/screener/company-welspunliv.html");
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/company/", exchange -> {
            String path = exchange.getRequestURI().getRawPath();
            requested.add(path);
            respond(exchange, 200, path.endsWith("/consolidated/") ? blank : full);
        });
        server.start();

        Optional<CompanyProfile> profile = client().fetchProfile("SBILIFE");

        assertEquals(List.of("/company/SBILIFE/consolidated/", "/company/SBILIFE/"), requested);
        assertTrue(profile.isPresent(), "the standalone page had the figures");
        assertEquals(23_968, profile.get().marketCapCr(), 0.01);
    }

    @Test
    @DisplayName("a company that neither page has a profile for is empty, not an error")
    void noProfileOnEitherPage() throws IOException {
        String blank = resource("/screener/company-sbilife-consolidated.html");
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/company/", exchange -> {
            requested.add(exchange.getRequestURI().getRawPath());
            respond(exchange, 200, blank);
        });
        server.start();

        assertTrue(client().fetchProfile("NOFIGURES").isEmpty());
        assertEquals(2, requested.size(), "both pages were asked");
    }

    private static String resource(String name) throws IOException {
        try (var in = ScreenerCompanyClientTest.class.getResourceAsStream(name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    @DisplayName("falls back to the standalone page for a company with no consolidated one")
    void standaloneFallback() throws IOException {
        serve(path -> path.endsWith("/consolidated/") ? 404 : 200);

        assertTrue(client().fetch("SMALLCO").isPresent());
        assertEquals(List.of("/company/SMALLCO/consolidated/", "/company/SMALLCO/"), requested);
    }

    @Test
    @DisplayName("a BSE scrip code answered with a redirect to the company's page under its symbol is followed once")
    void followsAScripCodeToTheCompanyPage() throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/company/", exchange -> {
            String path = exchange.getRequestURI().getRawPath();
            requested.add(path);
            if (path.startsWith("/company/500449/")) {
                exchange.getResponseHeaders().add("Location", path.replace("500449", "HOCL"));
                respond(exchange, 301, "");
            } else {
                respond(exchange, 200, PAGE);
            }
        });
        server.start();

        Optional<CompanyFundamentals> found = client().fetch("500449");

        assertEquals(List.of("/company/500449/consolidated/", "/company/HOCL/consolidated/"), requested);
        assertEquals(50.0, found.orElseThrow().ratios().get(ScreenerRatios.QTR_PROFIT_GROWTH), 1e-9);
    }

    @Test
    @DisplayName("a redirect is followed for a scrip code only, and only to another company page; a symbol's is still no page")
    void otherRedirectsAreNoPage() throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/company/", exchange -> {
            requested.add(exchange.getRequestURI().getRawPath());
            exchange.getResponseHeaders().add("Location", exchange.getRequestURI().getRawPath().contains("541144")
                    ? "/login/?next=/company/541144/" : "/company/OTHER/");
            respond(exchange, 302, "");
        });
        server.start();

        assertTrue(client().fetch("541144").isEmpty(), "a redirect to the login page is no page");
        assertTrue(client().fetch("ABC").isEmpty(), "a symbol's redirect is not followed");
        assertEquals(List.of("/company/541144/consolidated/", "/company/541144/", "/company/ABC/consolidated/",
                "/company/ABC/"), requested);
    }

    @Test
    @DisplayName("a symbol screener does not list is empty, not an error")
    void unknownSymbol() throws IOException {
        serve(path -> 404);

        assertFalse(client().fetch("NOPE").isPresent());
    }

    @Test
    @DisplayName("being rate limited is an error that says to stop, not an empty result")
    void rateLimited() throws IOException {
        serve(path -> 429);

        ScreenerException e = assertThrows(ScreenerException.class, () -> client().fetch("ITC"));
        assertTrue(e.getMessage().contains("429"));
        assertFalse(e.needsLogin());
        assertEquals(2, requested.size(), "it paused and asked once more before giving up");
    }

    @Test
    @DisplayName("a 429 that clears after a pause is retried, so one throttled read does not end the run")
    void retriesAfterAPause() throws IOException {
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        serve(path -> calls.incrementAndGet() == 1 ? 429 : 200);

        Optional<CompanyFundamentals> found = client().fetch("ITC");

        assertTrue(found.isPresent());
        assertEquals(List.of("/company/ITC/consolidated/", "/company/ITC/consolidated/"), requested);
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }
        exchange.close();
    }
}
