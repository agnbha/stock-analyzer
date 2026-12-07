package com.stockanalyzer.announcements;

import com.stockanalyzer.announcements.BseAnnouncementFeed.Item;
import com.stockanalyzer.markets.MarketDataException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** BSE's announcements feed, as BSE writes it: byte-order mark, scrip codes after the names, IST times. Made up. */
class BseAnnouncementFeedTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private HttpServer server;
    private final List<String> requests = new CopyOnWriteArrayList<>();

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    static final String FEED = "﻿" + """
            <?xml version="1.0" encoding="utf-8"?><rss version="2.0"><channel>
            <title>BSE - Latest Corporate Announcements</title><link>https://www.bseindia.com/corporates/ann.html</link>
            <item><title>Acme Widgets Ltd (500001)</title>
              <link>https://www.bseindia.com/xml-data/corpfiling/AttachLive/0000-acme.pdf</link><scripcode>500001</scripcode>
              <description>Press Release</description><pubDate>07-Dec-2026 12:13:39</pubDate></item>
            <item><title>Example Fixed Maturity Plan - Series 12 (100 Days)Regular Growth
             (544001)</title>
              <link>https://www.bseindia.com/xml-data/corpfiling/AttachLive/0000-fund.pdf</link><scripcode>544001</scripcode>
              <description>04122026</description><pubDate>07-Dec-2026 12:12:55</pubDate></item>
            <item><title>Bolt &amp; Nut Industries Ltd (500002)</title><link></link>
              <description>Please  find enclosed the
              report of the  registrar.</description><pubDate>07-Dec-2026 09:05:00</pubDate></item>
            <item><title>No Time Ltd (500003)</title><scripcode>500003</scripcode><description>x</description></item>
            <item><title>No Code Ltd</title><description>x</description><pubDate>07-Dec-2026 09:00:00</pubDate></item>
            </channel></rss>""";

    @Test
    @DisplayName("each item: the issuer without the code BSE writes after it, the code, the headline, IST times")
    void parse() {
        List<Item> items = BseAnnouncementFeed.parse(FEED, IST);

        assertEquals(3, items.size(), "an item without a time or a scrip code is left out");
        Item acme = items.get(0);
        assertEquals("500001", acme.scripCode());
        assertEquals("Acme Widgets Ltd", acme.company());
        assertEquals("Press Release", acme.headline());
        assertEquals("https://www.bseindia.com/xml-data/corpfiling/AttachLive/0000-acme.pdf", acme.fileUrl());
        assertEquals(LocalDateTime.of(2026, 12, 7, 12, 13, 39).atZone(IST).toEpochSecond(), acme.announcedAt());

        Item fund = items.get(1);
        assertEquals("544001", fund.scripCode());
        assertEquals("Example Fixed Maturity Plan - Series 12 (100 Days)Regular Growth", fund.company(),
                "only the code at the end goes, from the title's last line");

        Item bolt = items.get(2);
        assertEquals("500002", bolt.scripCode(), "no scripcode element: the code after the name");
        assertEquals("Bolt & Nut Industries Ltd", bolt.company());
        assertEquals("Please find enclosed the report of the registrar.", bolt.headline(), "runs of spaces as one");
        assertNull(bolt.fileUrl());
    }

    @Test
    @DisplayName("an item's key is the same on every read, differs between items, and is never an NSE item's")
    void keys() {
        List<Item> first = BseAnnouncementFeed.parse(FEED, IST);
        List<Item> again = BseAnnouncementFeed.parse(FEED, IST);
        assertEquals(first.stream().map(Item::id).toList(), again.stream().map(Item::id).toList());
        assertEquals(first.size(), first.stream().map(Item::id).distinct().count());
        assertNotEquals(first.get(0).id(), BseAnnouncementFeed.parse(FEED.replace("0000-acme", "0001-acme"), IST)
                .get(0).id(), "another document is another filing");
        assertNotEquals(RssXml.id("Acme Widgets Ltd", "07-Dec-2026 12:13:39", "Press Release"), first.get(0).id());
    }

    @Test
    @DisplayName("the feed is asked for compressed, with this app's name, and read whether it comes compressed or not")
    void read() throws IOException {
        serve(200, FEED, true);
        assertEquals(3, feed().read().size());
        assertEquals(List.of("gzip stock-analyzer/1.0"), requests);
        stop();
        serve(200, FEED, false);
        assertEquals(3, feed().read().size());
    }

    @Test
    @DisplayName("a refusal, a page that is not RSS, or a feed declaring a DTD fails the read")
    void failures() throws IOException {
        serve(403, "<HTML><HEAD><TITLE>Access Denied</TITLE></HEAD></HTML>", false);
        assertThrows(MarketDataException.class, () -> feed().read());
        stop();
        serve(200, "<!doctype html><html><body>BSE</body></html>", false);
        assertThrows(MarketDataException.class, () -> feed().read(), "the web page, not the feed");
        assertThrows(MarketDataException.class, () -> BseAnnouncementFeed.parse("""
                <?xml version="1.0"?><!DOCTYPE rss [<!ENTITY x SYSTEM "file:///etc/hosts">]>
                <rss><channel><item><title>&x; (500001)</title><pubDate>07-Dec-2026 10:00:00</pubDate></item>
                </channel></rss>""", IST), "no entity reaches outside the file");
    }

    private BseAnnouncementFeed feed() {
        return new BseAnnouncementFeed(HttpClient.newHttpClient(),
                "http://localhost:" + server.getAddress().getPort() + "/data/xml/announcements.xml", IST);
    }

    private void serve(int status, String body, boolean gzip) throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/data/xml/announcements.xml", exchange -> {
            requests.add(exchange.getRequestHeaders().getFirst("Accept-Encoding") + " "
                    + exchange.getRequestHeaders().getFirst("User-Agent"));
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            if (gzip) {
                ByteArrayOutputStream packed = new ByteArrayOutputStream();
                try (GZIPOutputStream out = new GZIPOutputStream(packed)) {
                    out.write(bytes);
                }
                bytes = packed.toByteArray();
                exchange.getResponseHeaders().add("Content-Encoding", "gzip");
            }
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
    }
}
