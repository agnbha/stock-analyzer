package com.stockanalyzer.announcements;

import com.stockanalyzer.markets.MarketDataException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * NSE's RSS feed of corporate announcements ({@code nsearchives.nseindia.com/content/RSS/Online_announcements.xml}), one
 * of the feeds NSE publishes for reading by machine (nseindia.com/rss-feed): the latest filings of every kind of issuer,
 * newest first, each with the issuer's name, NSE's line on the filing ending in {@code |SUBJECT: <subject>}, the time
 * and the document's link. Funds' daily NAV notices make up most of it; which items are a listed company's is decided
 * by the caller, from the name.
 */
public final class NseAnnouncementFeed {

    /**
     * An item of the feed as NSE gives it.
     *
     * @param id          a digest of the company, the time and NSE's line, the same on every read of the item
     * @param company     the issuer's name
     * @param symbolHint  the symbol NSE now and then starts its line with ("INFRABEES  : ..."), or null
     * @param category    NSE's subject, without the regulation's paragraph NSE sometimes adds to it
     * @param announcedAt epoch seconds
     * @param text        NSE's line without the subject, or null
     * @param fileUrl     the document, or null
     */
    public record Item(String id, String company, String symbolHint, String category, long announcedAt, String text,
                       String fileUrl) {
    }

    private static final Pattern SUBJECT = Pattern.compile("\\|\\s*SUBJECT\\s*:", Pattern.CASE_INSENSITIVE);
    private static final Pattern SYMBOL_FIRST = Pattern.compile("^([A-Z0-9][A-Z0-9&_-]*)\\s+:\\s+");
    /** "Bagging/Receiving of orders/contracts  (Sub-para 4-Para B)" is the subject without its paragraph. */
    private static final Pattern PARAGRAPH = Pattern.compile("\\s*-?\\s*\\(\\s*sub-para[^)]*\\)\\s*$",
            Pattern.CASE_INSENSITIVE);

    private final HttpClient httpClient;
    private final String url;
    private final ZoneId zone;

    /**
     * @param url  the feed's address
     * @param zone the exchange's time zone, which the feed's times are in
     */
    public NseAnnouncementFeed(HttpClient httpClient, String url, ZoneId zone) {
        this.httpClient = httpClient;
        this.url = url;
        this.zone = zone;
    }

    /** Every item in the feed now. */
    public List<Item> read() {
        HttpResponse<String> response;
        try {
            response = httpClient.send(HttpRequest.newBuilder(URI.create(url))
                    .version(HttpClient.Version.HTTP_1_1)
                    .timeout(Duration.ofSeconds(60))
                    .header("Accept", "application/rss+xml, application/xml")
                    .header("User-Agent", "stock-analyzer/1.0")
                    .GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new MarketDataException("could not reach NSE's announcements feed: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MarketDataException("interrupted while reading NSE's announcements feed", e);
        }
        if (response.statusCode() != 200) {
            throw new MarketDataException("NSE's announcements feed answered HTTP " + response.statusCode(), null);
        }
        return parse(response.body(), zone);
    }

    static List<Item> parse(String xml, ZoneId zone) {
        Document document = RssXml.document(xml, "NSE's announcements feed");
        NodeList nodes = document.getElementsByTagName("item");
        List<Item> items = new ArrayList<>(nodes.getLength());
        for (int i = 0; i < nodes.getLength(); i++) {
            Element item = (Element) nodes.item(i);
            String company = RssXml.text(item, "title");
            String published = RssXml.text(item, "pubDate");
            Long at = published == null ? null : RssXml.time(published, zone);
            if (company == null || at == null) {
                continue;
            }
            String description = RssXml.text(item, "description");
            String line = description;
            String category = null;
            if (description != null) {
                Matcher subject = SUBJECT.matcher(description);
                int last = -1;
                int end = -1;
                while (subject.find()) {
                    last = subject.start();
                    end = subject.end();
                }
                if (last >= 0) {
                    category = PARAGRAPH.matcher(description.substring(end).strip()).replaceFirst("")
                            .replaceAll("\\s+", " ");
                    line = description.substring(0, last).strip();
                }
            }
            String symbolHint = null;
            if (line != null) {
                Matcher first = SYMBOL_FIRST.matcher(line);
                if (first.find()) {
                    symbolHint = first.group(1);
                    line = line.substring(first.end()).strip();
                }
            }
            items.add(new Item(RssXml.id(company, published, description), company, symbolHint,
                    category == null || category.isEmpty() ? "Announcement" : category, at,
                    line == null || line.isEmpty() ? null : line, RssXml.text(item, "link")));
        }
        return items;
    }
}
