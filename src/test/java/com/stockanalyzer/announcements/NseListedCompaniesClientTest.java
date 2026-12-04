package com.stockanalyzer.announcements;

import com.stockanalyzer.announcements.NseListedCompaniesClient.Listing;
import com.stockanalyzer.markets.MarketDataException;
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
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** NSE's lists of listed companies, in the two layouts NSE writes them. The companies are made up. */
class NseListedCompaniesClientTest {

    static final String MAIN = """
            SYMBOL,NAME OF COMPANY, SERIES, DATE OF LISTING, PAID UP VALUE, MARKET LOT, ISIN NUMBER, FACE VALUE
            ACME,Acme Widgets Limited,EQ,06-OCT-2008,5,1,INE000A01011,5
            BOLTNUT,"Bolt & Nut Industries Limited, India",BE,03-MAY-1995,10,1,INE000B01011,10
            """;
    static final String SME = """
            SYMBOL,NAME_OF_COMPANY,SERIES,DATE_OF_LISTING,PAID_UP_VALUE,ISIN_NUMBER,FACE_VALUE,
            CRANE,Crane Limited,ST,02-Dec-26,10,INE000C01011,10,
            """;

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("both lists, their columns found by name whatever the spacing, the main board's first")
    void both() throws IOException {
        serve(Map.of("/content/equities/EQUITY_L.csv", MAIN, "/emerge/SME_EQUITY_L.csv", SME));

        List<Listing> listings = client().all();

        assertEquals(List.of(
                new Listing("ACME", "Acme Widgets Limited", "EQ", "INE000A01011", "main"),
                new Listing("BOLTNUT", "Bolt & Nut Industries Limited, India", "BE", "INE000B01011", "main"),
                new Listing("CRANE", "Crane Limited", "ST", "INE000C01011", "sme")), listings);
    }

    @Test
    @DisplayName("a list that is missing or not a list fails the read")
    void failures() throws IOException {
        serve(Map.of("/content/equities/EQUITY_L.csv", MAIN));
        assertThrows(MarketDataException.class, () -> client().all(), "the SME list answered 404");
        assertThrows(MarketDataException.class, () -> NseListedCompaniesClient.parse("<html>busy</html>", "main"));
        assertThrows(MarketDataException.class, () -> NseListedCompaniesClient.parse("SYMBOL,NAME OF COMPANY\n", "main"),
                "names no companies");
    }

    private NseListedCompaniesClient client() {
        String base = "http://localhost:" + server.getAddress().getPort();
        return new NseListedCompaniesClient(HttpClient.newHttpClient(), base + "/content/equities/EQUITY_L.csv",
                base + "/emerge/SME_EQUITY_L.csv");
    }

    private void serve(Map<String, String> files) throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/", exchange -> {
            String body = files.get(exchange.getRequestURI().getPath());
            byte[] bytes = (body == null ? "Not Found" : body).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(body == null ? 404 : 200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
    }
}
