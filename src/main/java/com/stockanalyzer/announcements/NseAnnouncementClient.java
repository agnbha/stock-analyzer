package com.stockanalyzer.announcements;

import com.fasterxml.jackson.databind.JsonNode;
import com.stockanalyzer.markets.MarketDataException;
import com.stockanalyzer.util.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The equity announcements NSE lists for a day on its Corporate Filings page
 * ({@code nseindia.in/companies-listing/corporate-filings-announcements}), from the data that page loads:
 * {@code /api/corporate-announcements?index=equities&from_date=DD-MM-YYYY&to_date=DD-MM-YYYY}, every filing of the main
 * board that day in one answer (a few hundred on an ordinary day). Each carries NSE's subject, its one line, the link to
 * the document filed and, since late November 2026, NSE's own summary of that document.
 *
 * <p>NSE's site turns away the default names HTTP libraries send, so requests carry the app's own, as the other NSE
 * clients' do.
 */
public final class NseAnnouncementClient {

    private static final DateTimeFormatter REQUEST = DateTimeFormatter.ofPattern("dd-MM-yyyy");
    private static final DateTimeFormatter DISSEMINATED = DateTimeFormatter.ofPattern("dd-MMM-yyyy HH:mm:ss",
            Locale.ENGLISH);
    private static final DateTimeFormatter SORTED = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final HttpClient httpClient;
    private final String url;
    private final ZoneId zone;

    /**
     * @param url  NSE's {@code /api/corporate-announcements} address
     * @param zone the exchange's time zone, which NSE's times are in
     */
    public NseAnnouncementClient(HttpClient httpClient, String url, ZoneId zone) {
        this.httpClient = httpClient;
        this.url = url;
        this.zone = zone;
    }

    /** Every equity announcement disseminated on {@code day}, as NSE lists them. */
    public List<Announcement> day(LocalDate day) {
        String address = url + "?index=equities&from_date=" + REQUEST.format(day) + "&to_date=" + REQUEST.format(day);
        HttpResponse<String> response;
        try {
            response = httpClient.send(HttpRequest.newBuilder(URI.create(address))
                    .version(HttpClient.Version.HTTP_1_1)
                    .timeout(Duration.ofSeconds(60))
                    .header("Accept", "application/json")
                    .header("User-Agent", "stock-analyzer/1.0")
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new MarketDataException("could not reach NSE's announcements: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MarketDataException("interrupted while reading NSE's announcements", e);
        }
        if (response.statusCode() != 200) {
            throw new MarketDataException("NSE's announcements answered HTTP " + response.statusCode() + " for " + day,
                    null);
        }
        return parse(response.body(), zone);
    }

    static List<Announcement> parse(String body, ZoneId zone) {
        JsonNode root;
        try {
            root = JsonMapper.INSTANCE.readTree(body);
        } catch (IOException e) {
            throw new MarketDataException("NSE's announcements were not JSON", e);
        }
        if (!root.isArray()) {
            throw new MarketDataException("NSE's announcements came back without a list", null);
        }
        List<Announcement> announcements = new ArrayList<>();
        for (JsonNode item : root) {
            String seqId = text(item, "seq_id");
            String symbol = text(item, "symbol");
            Long at = time(item, zone);
            if (seqId == null || symbol == null || at == null) {
                continue;
            }
            announcements.add(new Announcement(seqId, symbol, text(item, "sm_name"), text(item, "sm_isin"),
                    orElse(text(item, "desc"), "Announcement"), at, text(item, "attchmntText"),
                    text(item, "voiceSummary"), text(item, "attchmntFile"), text(item, "attFileSize")));
        }
        return announcements;
    }

    private static Long time(JsonNode item, ZoneId zone) {
        for (String field : new String[]{"an_dt", "exchdisstime", "sort_date"}) {
            String value = text(item, field);
            if (value == null) {
                continue;
            }
            try {
                LocalDateTime local = field.equals("sort_date") ? LocalDateTime.parse(value, SORTED)
                        : LocalDateTime.parse(value, DISSEMINATED);
                return local.atZone(zone).toEpochSecond();
            } catch (DateTimeParseException e) {
                // try the next field
            }
        }
        return null;
    }

    /** The field's text, trimmed; null for a missing, blank or "-" value (NSE's way of saying none). */
    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        String text = value.asText().trim();
        return text.isEmpty() || text.equals("-") ? null : text;
    }

    private static String orElse(String value, String fallback) {
        return value == null ? fallback : value;
    }
}
