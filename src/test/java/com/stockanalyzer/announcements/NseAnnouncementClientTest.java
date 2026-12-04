package com.stockanalyzer.announcements;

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
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** NSE's list of a day's announcements, from a stand-in answering as NSE's site does. The companies are made up. */
class NseAnnouncementClientTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private HttpServer server;
    private final List<String> asked = new CopyOnWriteArrayList<>();
    private final List<String> agents = new CopyOnWriteArrayList<>();

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private static final String DAY = """
            [{"an_dt":"02-Dec-2026 23:56:03","attchmntFile":"https://archives.example/corporate/ACME_02122026.pdf",
              "attchmntText":"Acme Widgets Limited has informed the Exchange about a press release.",
              "desc":"Press Release","seq_id":"900001","sm_isin":"INE000A01011","sm_name":"Acme Widgets Limited",
              "sort_date":"2026-12-02 23:56:03","symbol":"ACME","attFileSize":"400.88 KB",
              "voiceSummary":"Acme Widgets Limited won an order worth Rs 120 crore. Delivery is due within a year."},
             {"an_dt":"02-Dec-2026 10:05:00","attchmntFile":"-",
              "attchmntText":"Bolt Industries Limited has informed the Exchange about Spurt in Volume",
              "desc":"Spurt in Volume","seq_id":"900002","sm_name":"Bolt Industries Limited","symbol":"BOLT",
              "voiceSummary":null},
             {"an_dt":"garbled","sort_date":"2026-12-02 09:15:30","desc":null,"seq_id":"900003","symbol":"CRANE",
              "attchmntText":"  "},
             {"an_dt":"02-Dec-2026 11:00:00","desc":"Updates","symbol":"NOSEQ"}]""";

    @Test
    @DisplayName("each filing with NSE's subject, line, summary and document; '-' and blanks are none; IST times")
    void parse() throws IOException {
        serve(200, DAY);

        List<Announcement> day = client().day(LocalDate.of(2026, 12, 2));

        assertEquals(List.of("/api/corporate-announcements?index=equities&from_date=02-12-2026&to_date=02-12-2026"),
                asked);
        assertEquals("stock-analyzer/1.0", agents.getFirst());
        assertEquals(3, day.size(), "one without NSE's number is left out");
        Announcement acme = day.get(0);
        assertEquals(new Announcement("900001", "ACME", "Acme Widgets Limited", "INE000A01011", "Press Release",
                LocalDateTime.of(2026, 12, 2, 23, 56, 3).atZone(IST).toEpochSecond(),
                "Acme Widgets Limited has informed the Exchange about a press release.",
                "Acme Widgets Limited won an order worth Rs 120 crore. Delivery is due within a year.",
                "https://archives.example/corporate/ACME_02122026.pdf", "400.88 KB"), acme);
        Announcement bolt = day.get(1);
        assertNull(bolt.fileUrl(), "'-' is NSE's way of saying no document");
        assertNull(bolt.summary());
        Announcement crane = day.get(2);
        assertEquals(LocalDateTime.of(2026, 12, 2, 9, 15, 30).atZone(IST).toEpochSecond(), crane.announcedAt(),
                "a time NSE garbled in one field is read from the next");
        assertEquals("Announcement", crane.category(), "no subject given");
        assertNull(crane.oneLiner(), "blank is none");
    }

    @Test
    @DisplayName("a refusal or a page that is not the list fails the day, to be read again by the next run")
    void failures() throws IOException {
        serve(403, "<HTML><TITLE>Access Denied</TITLE></HTML>");
        assertThrows(MarketDataException.class, () -> client().day(LocalDate.of(2026, 12, 2)));
        stop();
        serve(200, "{\"error\":\"too many\"}");
        assertThrows(MarketDataException.class, () -> client().day(LocalDate.of(2026, 12, 2)));
    }

    private NseAnnouncementClient client() {
        return new NseAnnouncementClient(HttpClient.newHttpClient(),
                "http://localhost:" + server.getAddress().getPort() + "/api/corporate-announcements", IST);
    }

    private void serve(int status, String body) throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/api/corporate-announcements", exchange -> {
            asked.add(exchange.getRequestURI().toString());
            agents.add(exchange.getRequestHeaders().getFirst("User-Agent"));
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
    }
}
