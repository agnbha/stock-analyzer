package com.stockanalyzer.markets;

import com.stockanalyzer.sector.SectorCatalog;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.Month;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads NSDL's fortnightly sector-wise report of foreign portfolio investment (FPI): for each of the 22 sectors, what FPIs
 * hold (assets under custody, AUC) at the end of a fortnight and what they bought less sold during it, in rupees crore.
 * Only the equity column is kept; the report also splits debt, hybrid, mutual funds and AIFs, and has rows for sovereign
 * debt and others, which belong to no sector.
 *
 * <p>The reports are static pages, one for each 15th and month end, listed in a drop-down on NSDL's FPI site. The listing
 * names each page, so the file names (which NSDL has spelled many ways over the years) are never worked out. A page is
 * read once however many sectors and figures are asked of it. Each carries the previous fortnight's columns as well; they
 * are left to the previous page, which is the one that has them in their final form.
 *
 * <p>NSDL's site drops the connection for the default names that HTTP libraries send, so requests carry this app's own
 * name, as the other market clients do.
 */
public final class NsdlSectorFpiClient {

    /** The figures kept, one series each for every sector. */
    public enum Figure {
        /** Equity bought less sold by FPIs during the fortnight ending on the report's date. */
        NET_EQUITY,
        /** The equity FPIs held at the end of that day, at that day's prices. */
        EQUITY_AUC
    }

    /** One report: each sector's figures, by the sector's code. */
    record Report(LocalDate date, Map<String, Double> netEquity, Map<String, Double> equityAuc) {
    }

    private static final Pattern OPTION = Pattern.compile("(?is)<option[^>]*value=\"([^\"]*FIIInvestSector[^\"]*)\"");
    private static final Pattern FILE = Pattern.compile("FIIInvestSector_?([A-Za-z]+?)(\\d{2})(\\d{4})\\.html?$");
    private static final Pattern ROW = Pattern.compile("(?is)<tr[^>]*>(.*?)</tr>");
    private static final Pattern CELL = Pattern.compile("(?is)<t[dh]([^>]*)>(.*?)</t[dh]>");
    private static final Pattern COLSPAN = Pattern.compile("(?i)colspan\\s*=\\s*['\"]?(\\d+)");
    private static final Pattern CAPTION_DATE = Pattern.compile("([A-Za-z]+)\\s+(\\d{1,2}),?\\s+(\\d{4})\\s*$");

    private final HttpClient httpClient;
    private final String listingUrl;
    private final Duration pause;
    private final SectorCatalog catalog;
    private SortedMap<LocalDate, URI> listing;
    private boolean asked;
    private final Map<LocalDate, Report> reports = new HashMap<>();
    private final Map<LocalDate, MarketDataException> failed = new HashMap<>();

    /**
     * @param listingUrl the page with the drop-down of reports, FPI_Fortnightly_Selection.aspx
     * @param pause      between two requests, so a first read of two years does not hurry the site
     */
    public NsdlSectorFpiClient(HttpClient httpClient, String listingUrl, Duration pause, SectorCatalog catalog) {
        this.httpClient = httpClient;
        this.listingUrl = listingUrl;
        this.pause = pause;
        this.catalog = catalog;
    }

    /** One sector's figure from every report dated {@code from} or later, oldest first, dated by the fortnight's end. */
    public List<Observation> fetch(Figure figure, String sectorCode, LocalDate from) {
        List<Observation> observations = new ArrayList<>();
        for (LocalDate date : listing().tailMap(from).keySet()) {
            Report report = report(date);
            Double value = (figure == Figure.NET_EQUITY ? report.netEquity() : report.equityAuc()).get(sectorCode);
            if (value != null) {
                observations.add(new Observation(report.date(), value));
            }
        }
        return observations;
    }

    private SortedMap<LocalDate, URI> listing() {
        if (listing == null) {
            listing = parseListing(send(listingUrl), URI.create(listingUrl));
            if (listing.isEmpty()) {
                throw new MarketDataException("NSDL's page of sector-wise FPI reports lists none", null);
            }
        }
        return listing;
    }

    private Report report(LocalDate date) {
        if (failed.containsKey(date)) {
            throw failed.get(date);
        }
        Report report = reports.get(date);
        if (report == null) {
            try {
                report = parse(send(listing().get(date).toString()), catalog);
                reports.put(date, report);
            } catch (MarketDataException e) {
                failed.put(date, e);
                throw e;
            }
        }
        return report;
    }

    private String send(String url) {
        try {
            if (asked && !pause.isZero()) {
                Thread.sleep(pause.toMillis());
            }
            asked = true;
            HttpResponse<String> response = httpClient.send(HttpRequest.newBuilder(URI.create(url))
                    .version(HttpClient.Version.HTTP_1_1)
                    .timeout(Duration.ofSeconds(60))
                    .header("User-Agent", "stock-analyzer/1.0")
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                throw new MarketDataException("NSDL's sector-wise FPI report " + url + " answered HTTP "
                        + response.statusCode(), null);
            }
            return response.body();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MarketDataException("interrupted while reading NSDL's sector-wise FPI reports", e);
        } catch (java.io.IOException e) {
            throw new MarketDataException("could not reach NSDL's sector-wise FPI reports: " + e.getMessage(), e);
        }
    }

    /**
     * The report files the drop-down lists, by the date in each file's name. The values start with {@code ~/}, the
     * site's root, which is where {@code listingUrl}'s address is resolved from.
     */
    static SortedMap<LocalDate, URI> parseListing(String page, URI listingUrl) {
        SortedMap<LocalDate, URI> files = new TreeMap<>();
        Matcher option = OPTION.matcher(page);
        while (option.find()) {
            String value = option.group(1).strip();
            Matcher file = FILE.matcher(value);
            if (!file.find()) {
                continue;
            }
            Month month = month(file.group(1));
            if (month == null) {
                continue;
            }
            LocalDate date = LocalDate.of(Integer.parseInt(file.group(3)), month, Integer.parseInt(file.group(2)));
            files.put(date, listingUrl.resolve(value.startsWith("~/") ? "/" + value.substring(2) : value));
        }
        return files;
    }

    /**
     * The sector table. Its first header row names the blocks of columns, each as wide as the figures it holds in rupees
     * crore and then in US dollars ("AUC as on October 31, 2026", "Net Investment October 16-31, 2026", ...); the last of
     * each kind is the report's own fortnight. A block starts with equity. Rows of sectors the catalog does not know
     * (sovereign debt, others, the grand total) are left out.
     */
    static Report parse(String page, SectorCatalog catalog) {
        List<List<Cell>> rows = new ArrayList<>();
        Matcher row = ROW.matcher(page);
        while (row.find()) {
            List<Cell> cells = new ArrayList<>();
            Matcher cell = CELL.matcher(row.group(1));
            while (cell.find()) {
                Matcher span = COLSPAN.matcher(cell.group(1));
                cells.add(new Cell(text(cell.group(2)), span.find() ? Integer.parseInt(span.group(1)) : 1));
            }
            rows.add(cells);
        }
        int auc = -1;
        int net = -1;
        LocalDate date = null;
        for (List<Cell> cells : rows) {
            int column = 0;
            int lastAuc = -1;
            int lastNet = -1;
            LocalDate lastDate = null;
            for (Cell cell : cells) {
                if (cell.text().startsWith("AUC as on")) {
                    lastAuc = column;
                    lastDate = captionDate(cell.text());
                } else if (cell.text().startsWith("Net Investment")) {
                    lastNet = column;
                }
                column += cell.span();
            }
            if (lastAuc >= 0 && lastNet >= 0 && lastDate != null) {
                auc = lastAuc;
                net = lastNet;
                date = lastDate;
                break;
            }
        }
        if (date == null) {
            throw new MarketDataException("NSDL's sector-wise FPI report has no header naming its fortnight", null);
        }
        Map<String, Double> netEquity = new HashMap<>();
        Map<String, Double> equityAuc = new HashMap<>();
        for (List<Cell> cells : rows) {
            if (cells.size() < 3 || cells.get(1).span() != 1) {
                continue;
            }
            SectorCatalog.Sector sector = catalog.byName(cells.get(1).text()).orElse(null);
            if (sector == null) {
                continue;
            }
            // The cells of a figure row are one a column, the first two being the number and the sector.
            netEquity.put(sector.code(), amount(cells, net, sector));
            equityAuc.put(sector.code(), amount(cells, auc, sector));
        }
        if (netEquity.size() != catalog.sectors().size()) {
            throw new MarketDataException("NSDL's sector-wise FPI report for " + date + " has " + netEquity.size()
                    + " of the " + catalog.sectors().size() + " sectors", null);
        }
        return new Report(date, netEquity, equityAuc);
    }

    private static LocalDate captionDate(String caption) {
        Matcher m = CAPTION_DATE.matcher(caption);
        Month month = m.find() ? month(m.group(1)) : null;
        return month == null ? null
                : LocalDate.of(Integer.parseInt(m.group(3)), month, Integer.parseInt(m.group(2)));
    }

    /** The figure {@code column} cells in, the row's cells being one a column. */
    private static double amount(List<Cell> cells, int column, SectorCatalog.Sector sector) {
        if (column >= cells.size()) {
            throw new MarketDataException("NSDL's sector-wise FPI table has a short row for " + sector.name(), null);
        }
        String text = cells.get(column).text().replace(",", "").strip();
        if (text.isEmpty() || text.equals("-")) {
            return 0;
        }
        boolean negative = text.startsWith("(") && text.endsWith(")");
        try {
            double value = Double.parseDouble(negative ? text.substring(1, text.length() - 1) : text);
            return negative ? -value : value;
        } catch (NumberFormatException e) {
            throw new MarketDataException("NSDL's sector-wise FPI table has an unreadable figure for "
                    + sector.name() + ": " + cells.get(column).text(), e);
        }
    }

    private static Month month(String name) {
        String key = name.strip().toLowerCase(Locale.ROOT);
        if (key.length() < 3) {
            return null;
        }
        for (Month month : Month.values()) {
            if (month.name().toLowerCase(Locale.ROOT).startsWith(key.substring(0, 3))) {
                return month;
            }
        }
        return null;
    }

    private record Cell(String text, int span) {
    }

    private static String text(String html) {
        return html.replaceAll("<[^>]+>", " ").replace("&amp;", "&").replace("&nbsp;", " ").replace("&#39;", "'")
                .replaceAll("\\s+", " ").strip();
    }
}
