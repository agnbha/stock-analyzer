package com.stockanalyzer.announcements;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A company listed on both exchanges files each document with both, and each exchange puts it out a few minutes apart
 * under its own words, with no number the two share. A BSE filing is taken for the NSE one of the same company nearest
 * to it in time, within a window, each filing paired once: the nearest pairs are taken first, so two filings a company
 * makes within the hour pair with their own twins. A BSE filing with no NSE filing near it stays its own: a takeover-code
 * disclosure only BSE puts out, or a filing NSE's feed did not carry.
 */
public final class Twins {

    /** A filing as paired: by its company's symbol and its time. */
    public record Filing(String id, String symbol, long at) {
    }

    private Twins() {
    }

    /**
     * @param nse           NSE's filings that may be paired
     * @param bse           BSE's filings to pair
     * @param windowSeconds how far apart in time a pair may be
     * @return each paired BSE filing's id, with the id of the NSE filing it is a copy of
     */
    public static Map<String, String> pair(List<Filing> nse, List<Filing> bse, long windowSeconds) {
        Map<String, List<Filing>> nseBySymbol = new HashMap<>();
        for (Filing n : nse) {
            nseBySymbol.computeIfAbsent(n.symbol(), k -> new ArrayList<>()).add(n);
        }
        record Candidate(Filing bse, Filing nse, long apart) {
        }
        List<Candidate> candidates = new ArrayList<>();
        for (Filing b : bse) {
            for (Filing n : nseBySymbol.getOrDefault(b.symbol(), List.of())) {
                long apart = Math.abs(b.at() - n.at());
                if (apart <= windowSeconds) {
                    candidates.add(new Candidate(b, n, apart));
                }
            }
        }
        candidates.sort(Comparator.comparingLong(Candidate::apart)
                .thenComparingLong(c -> c.bse().at()).thenComparing(c -> c.bse().id()).thenComparing(c -> c.nse().id()));
        Map<String, String> pairs = new HashMap<>();
        Set<String> nseTaken = new HashSet<>();
        for (Candidate c : candidates) {
            if (!pairs.containsKey(c.bse().id()) && !nseTaken.contains(c.nse().id())) {
                pairs.put(c.bse().id(), c.nse().id());
                nseTaken.add(c.nse().id());
            }
        }
        return pairs;
    }
}
