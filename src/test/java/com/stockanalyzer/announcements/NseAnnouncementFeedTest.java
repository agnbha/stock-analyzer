package com.stockanalyzer.announcements;

import com.stockanalyzer.announcements.NseAnnouncementFeed.Item;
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
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** NSE's announcements feed, from a stand-in answering as NSE's archive host does. The issuers are made up. */
class NseAnnouncementFeedTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private HttpServer server;
    private final List<String> agents = new CopyOnWriteArrayList<>();

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    static final String FEED = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0"><channel>
            <title>NSE News - Latest Announcements</title><ttl>5</ttl>
            <item><title>Acme Widgets Limited</title>
              <link>https://archives.example/corporate/ACME_02122026.pdf</link>
              <description>Acme Widgets Limited has informed the Exchange that it won an order worth Rs 120 crore. |SUBJECT: Bagging/Receiving of orders/contracts  (Sub-para 4-Para B)</description>
              <pubDate>02-Dec-2026 23:56:03</pubDate></item>
            <item><title>Example ETF Nifty BeES</title><link></link>
              <description>EXAMPLEBEES  : Example Asset Management Limited has informed the Exchange that the NAV as on December 01, 2026 is Rs. 12.34. |SUBJECT: Declaration of NAV</description>
              <pubDate>02-Dec-2026 09:47:00</pubDate></item>
            <item><title>Bolt &amp; Nut Industries Limited</title>
              <description>Bolt &amp; Nut Industries Limited has informed the Exchange about a suit filed. |SUBJECT: Pendency of any litigation(s) or dispute(s)-(Sub-para 8-Para B)</description>
              <pubDate>02-Dec-2026 10:05:00</pubDate></item>
            <item><title>Crane Limited</title><description>   </description><pubDate>Wed, 02 Dec 2026 04:00:00 GMT</pubDate></item>
            <item><title>No Time Limited</title><description>x |SUBJECT: Updates</description><pubDate>garbled</pubDate></item>
            <item><title> </title><description>x |SUBJECT: Updates</description><pubDate>02-Dec-2026 11:00:00</pubDate></item>
            </channel></rss>""";

    @Test
    @DisplayName("each item: the issuer, NSE's line without its subject, the subject without its paragraph, IST times")
    void parse() throws IOException {
        serve(200, FEED);

        List<Item> items = feed().read();

        assertEquals("stock-analyzer/1.0", agents.getFirst());
        assertEquals(4, items.size(), "one with no time and one with no issuer are left out");
        Item acme = items.get(0);
        assertEquals("Acme Widgets Limited", acme.company());
        assertEquals("Bagging/Receiving of orders/contracts", acme.category());
        assertEquals("Acme Widgets Limited has informed the Exchange that it won an order worth Rs 120 crore.", acme.text());
        assertEquals("https://archives.example/corporate/ACME_02122026.pdf", acme.fileUrl());
        assertEquals(LocalDateTime.of(2026, 12, 2, 23, 56, 3).atZone(IST).toEpochSecond(), acme.announcedAt());
        assertNull(acme.symbolHint());

        Item fund = items.get(1);
        assertEquals("EXAMPLEBEES", fund.symbolHint(), "the symbol NSE starts its line with");
        assertEquals("Example Asset Management Limited has informed the Exchange that the NAV as on December 01, 2026 "
                + "is Rs. 12.34.", fund.text());
        assertNull(fund.fileUrl(), "an empty link is none");

        Item bolt = items.get(2);
        assertEquals("Bolt & Nut Industries Limited", bolt.company());
        assertEquals("Pendency of any litigation(s) or dispute(s)", bolt.category());

        Item crane = items.get(3);
        assertEquals("Announcement", crane.category(), "no subject given");
        assertNull(crane.text(), "blank is none");
        assertEquals(LocalDateTime.of(2026, 12, 2, 9, 30).atZone(IST).toEpochSecond(), crane.announcedAt(),
                "an RSS-standard date is read too");
    }

    @Test
    @DisplayName("an item's key is the same on every read and differs between items")
    void keys() {
        List<Item> first = NseAnnouncementFeed.parse(FEED, IST);
        List<Item> again = NseAnnouncementFeed.parse(FEED, IST);
        assertEquals(first.stream().map(Item::id).toList(), again.stream().map(Item::id).toList());
        assertEquals(first.size(), first.stream().map(Item::id).distinct().count());
        assertNotEquals(first.get(0).id(), NseAnnouncementFeed.parse(FEED.replace("120 crore", "121 crore"), IST)
                .get(0).id(), "a filing NSE words differently is another");
    }

    @Test
    @DisplayName("a refusal, a page that is not RSS, or a feed declaring a DTD fails the read")
    void failures() throws IOException {
        serve(403, "<HTML><TITLE>Access Denied</TITLE></HTML>");
        assertThrows(MarketDataException.class, () -> feed().read());
        stop();
        serve(200, "<html><body>maintenance</body></html>");
        assertThrows(MarketDataException.class, () -> feed().read(), "no channel");
        assertThrows(MarketDataException.class, () -> NseAnnouncementFeed.parse("""
                <?xml version="1.0"?><!DOCTYPE rss [<!ENTITY x SYSTEM "file:///etc/hosts">]>
                <rss><channel><item><title>&x;</title><pubDate>02-Dec-2026 10:00:00</pubDate></item></channel></rss>""",
                IST), "no entity reaches outside the file");
    }

    private NseAnnouncementFeed feed() {
        return new NseAnnouncementFeed(HttpClient.newHttpClient(),
                "http://localhost:" + server.getAddress().getPort() + "/content/RSS/Online_announcements.xml", IST);
    }

    private void serve(int status, String body) throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/content/RSS/Online_announcements.xml", exchange -> {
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
