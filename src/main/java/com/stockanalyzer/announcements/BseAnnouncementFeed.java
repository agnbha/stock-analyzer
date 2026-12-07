package com.stockanalyzer.announcements;

import com.stockanalyzer.markets.MarketDataException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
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
import java.util.zip.GZIPInputStream;

/**
 * BSE's RSS feed of corporate announcements ({@code www.bseindia.com/data/xml/announcements.xml}, "BSE - Latest
 * Corporate Announcements"): every filing of the day so far, newest first, each with the issuer's name and BSE scrip
 * code, the filing's headline, the time and the document's link. It starts afresh each day. Funds' and debt issuers'
 * notices make up most of it; which scrip codes are a listed company's shares is decided by the caller.
 *
 * <p>BSE gives no subject: the headline is the company's own words, often the subject itself ("Press Release"), now and
 * then the first lines of its letter. The file is about 2 MB, so it is asked for compressed (about 100 KB).
 */
public final class BseAnnouncementFeed {

    /**
     * An item of the feed as BSE gives it.
     *
     * @param id          a digest of the scrip code, the time, the headline and the link, the same on every read
     * @param scripCode   BSE's number for the security, such as "500325"
     * @param company     the issuer's name, without the scrip code BSE writes after it
     * @param announcedAt epoch seconds
     * @param headline    the filing's headline, or null
     * @param fileUrl     the document, or null
     */
    public record Item(String id, String scripCode, String company, long announcedAt, String headline,
                       String fileUrl) {
    }

    /** "Ester Industries Ltd (500136)": the code BSE writes after the name, on the title's last line. */
    private static final Pattern CODE_AFTER_NAME = Pattern.compile("\\s*\\(\\s*(\\d+)\\s*\\)\\s*$");

    private final HttpClient httpClient;
    private final String url;
    private final ZoneId zone;

    /**
     * @param url  the feed's address
     * @param zone the exchange's time zone, which the feed's times are in
     */
    public BseAnnouncementFeed(HttpClient httpClient, String url, ZoneId zone) {
        this.httpClient = httpClient;
        this.url = url;
        this.zone = zone;
    }

    /** Every item in the feed now. */
    public List<Item> read() {
        HttpResponse<byte[]> response;
        try {
            response = httpClient.send(HttpRequest.newBuilder(URI.create(url))
                    .version(HttpClient.Version.HTTP_1_1)
                    .timeout(Duration.ofSeconds(60))
                    .header("Accept", "application/rss+xml, application/xml")
                    .header("Accept-Encoding", "gzip")
                    .header("User-Agent", "stock-analyzer/1.0")
                    .GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException e) {
            throw new MarketDataException("could not reach BSE's announcements feed: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MarketDataException("interrupted while reading BSE's announcements feed", e);
        }
        if (response.statusCode() != 200) {
            throw new MarketDataException("BSE's announcements feed answered HTTP " + response.statusCode(), null);
        }
        boolean gzip = response.headers().firstValue("Content-Encoding").map(v -> v.equalsIgnoreCase("gzip"))
                .orElse(false);
        return parse(body(response.body(), gzip), zone);
    }

    /** The body as text, unpacked when it came compressed. */
    static String body(byte[] bytes, boolean gzip) {
        if (!gzip) {
            return new String(bytes, StandardCharsets.UTF_8);
        }
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new MarketDataException("BSE's announcements feed came back unreadable: " + e.getMessage(), e);
        }
    }

    static List<Item> parse(String xml, ZoneId zone) {
        Document document = RssXml.document(xml, "BSE's announcements feed");
        NodeList nodes = document.getElementsByTagName("item");
        List<Item> items = new ArrayList<>(nodes.getLength());
        for (int i = 0; i < nodes.getLength(); i++) {
            Element item = (Element) nodes.item(i);
            String title = RssXml.text(item, "title");
            String published = RssXml.text(item, "pubDate");
            Long at = published == null ? null : RssXml.time(published, zone);
            if (title == null || at == null) {
                continue;
            }
            String code = RssXml.text(item, "scripcode");
            String company = title;
            Matcher after = CODE_AFTER_NAME.matcher(title);
            if (after.find()) {
                company = title.substring(0, after.start());
                if (code == null) {
                    code = after.group(1);
                }
            }
            company = company.replaceAll("\\s+", " ").strip();
            if (code == null || company.isEmpty()) {
                continue;
            }
            String headline = RssXml.text(item, "description");
            if (headline != null) {
                headline = headline.replaceAll("\\s+", " ");
            }
            String link = RssXml.text(item, "link");
            items.add(new Item(RssXml.id("BSE", code, published, headline, link), code, company, at, headline, link));
        }
        return items;
    }
}
