package com.stockanalyzer.announcements;

import com.stockanalyzer.markets.MarketDataException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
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

    private static final DateTimeFormatter NSE_TIME = DateTimeFormatter.ofPattern("dd-MMM-yyyy HH:mm:ss", Locale.ENGLISH);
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
        Document document;
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            // A feed has no business declaring a DTD: refuse one, and with it any entity reaching outside the file.
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            document = factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
        } catch (ParserConfigurationException | SAXException | IOException e) {
            throw new MarketDataException("NSE's announcements feed was not RSS: " + e.getMessage(), e);
        }
        if (document.getElementsByTagName("channel").getLength() == 0) {
            throw new MarketDataException("NSE's announcements feed came back without a channel", null);
        }
        NodeList nodes = document.getElementsByTagName("item");
        List<Item> items = new ArrayList<>(nodes.getLength());
        for (int i = 0; i < nodes.getLength(); i++) {
            Element item = (Element) nodes.item(i);
            String company = text(item, "title");
            String published = text(item, "pubDate");
            Long at = published == null ? null : time(published, zone);
            if (company == null || at == null) {
                continue;
            }
            String description = text(item, "description");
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
            items.add(new Item(id(company, published, description), company, symbolHint,
                    category == null || category.isEmpty() ? "Announcement" : category, at,
                    line == null || line.isEmpty() ? null : line, text(item, "link")));
        }
        return items;
    }

    /** NSE writes "04-Dec-2026 09:56:27", in the exchange's time; an RSS-standard date is read too, should it switch. */
    private static Long time(String value, ZoneId zone) {
        try {
            return LocalDateTime.parse(value, NSE_TIME).atZone(zone).toEpochSecond();
        } catch (DateTimeParseException e) {
            try {
                return ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond();
            } catch (DateTimeParseException again) {
                return null;
            }
        }
    }

    private static String id(String company, String published, String description) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            byte[] digest = sha.digest((company + "\n" + published + "\n" + (description == null ? "" : description))
                    .getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is part of every JDK", e);
        }
    }

    /** The child element's text, trimmed; null when it is missing or blank. */
    private static String text(Element item, String tag) {
        NodeList found = item.getElementsByTagName(tag);
        if (found.getLength() == 0) {
            return null;
        }
        String text = found.item(0).getTextContent();
        if (text == null) {
            return null;
        }
        text = text.strip();
        return text.isEmpty() ? null : text;
    }
}
