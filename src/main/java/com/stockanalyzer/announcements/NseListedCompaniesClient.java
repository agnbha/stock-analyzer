package com.stockanalyzer.announcements;

import com.stockanalyzer.canslim.GrowwInstrumentCatalog;
import com.stockanalyzer.markets.MarketDataException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * NSE's lists of the companies with shares listed on it, files NSE keeps in its archive for download: the main board's
 * ({@code content/equities/EQUITY_L.csv}) and the SME platform's ({@code emerge/corporates/content/SME_EQUITY_L.csv}).
 * Each row is a symbol with the company's name as NSE writes it everywhere else, its series and its ISIN; the
 * announcements feed names companies, not symbols, and these turn one into the other.
 */
public final class NseListedCompaniesClient {

    /**
     * @param board {@code main} or {@code sme}
     */
    public record Listing(String symbol, String name, String series, String isin, String board) {
    }

    private final HttpClient httpClient;
    private final String mainBoardUrl;
    private final String smeUrl;

    public NseListedCompaniesClient(HttpClient httpClient, String mainBoardUrl, String smeUrl) {
        this.httpClient = httpClient;
        this.mainBoardUrl = mainBoardUrl;
        this.smeUrl = smeUrl;
    }

    /** Both lists, the main board's first. */
    public List<Listing> all() {
        List<Listing> all = new ArrayList<>(parse(fetch(mainBoardUrl), "main"));
        all.addAll(parse(fetch(smeUrl), "sme"));
        return all;
    }

    private String fetch(String url) {
        try {
            HttpResponse<String> response = httpClient.send(HttpRequest.newBuilder(URI.create(url))
                    .version(HttpClient.Version.HTTP_1_1)
                    .timeout(Duration.ofSeconds(60))
                    .header("Accept", "text/csv")
                    .header("User-Agent", "stock-analyzer/1.0")
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new MarketDataException("NSE's list of listed companies (" + url + ") answered HTTP "
                        + response.statusCode(), null);
            }
            return response.body();
        } catch (IOException e) {
            throw new MarketDataException("could not reach NSE's list of listed companies: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MarketDataException("interrupted while reading NSE's list of listed companies", e);
        }
    }

    /**
     * The rows after the header, its columns found by name: the main board's file says {@code NAME OF COMPANY} and
     * {@code ISIN NUMBER}, the SME file {@code NAME_OF_COMPANY} and {@code ISIN_NUMBER}, both with stray spaces.
     */
    static List<Listing> parse(String csv, String board) {
        String[] lines = csv.strip().split("\r?\n");
        List<String> header = GrowwInstrumentCatalog.splitCsv(lines[0].replace("﻿", ""));
        int symbol = column(header, "SYMBOL");
        int name = column(header, "NAMEOFCOMPANY");
        int series = column(header, "SERIES");
        int isin = column(header, "ISINNUMBER");
        if (symbol < 0 || name < 0) {
            throw new MarketDataException("NSE's " + board + " list has no symbol or name column; it began: "
                    + lines[0].substring(0, Math.min(80, lines[0].length())), null);
        }
        List<Listing> listings = new ArrayList<>();
        for (int i = 1; i < lines.length; i++) {
            List<String> row = GrowwInstrumentCatalog.splitCsv(lines[i]);
            String s = cell(row, symbol);
            String n = cell(row, name);
            if (s != null && n != null) {
                listings.add(new Listing(s.toUpperCase(Locale.ROOT), n, cell(row, series), cell(row, isin), board));
            }
        }
        if (listings.isEmpty()) {
            throw new MarketDataException("NSE's " + board + " list names no companies", null);
        }
        return listings;
    }

    private static int column(List<String> header, String name) {
        for (int i = 0; i < header.size(); i++) {
            if (header.get(i).toUpperCase(Locale.ROOT).replaceAll("[^A-Z]", "").equals(name)) {
                return i;
            }
        }
        return -1;
    }

    private static String cell(List<String> row, int column) {
        if (column < 0 || column >= row.size()) {
            return null;
        }
        String value = row.get(column).strip();
        return value.isEmpty() ? null : value;
    }
}
