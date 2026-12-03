package com.stockanalyzer.store;

import com.stockanalyzer.sector.NseQuoteClient.Classification;

import java.util.Map;

/** NSE's industry classification of each stock, as its quote page gives it, and when it was last asked for. */
public interface IndustryRepository {

    /** When each instrument's classification was last asked of NSE, by instrument id. */
    Map<Long, Long> checkedAt();

    /**
     * Stores what NSE gave for an instrument, replacing what was held.
     *
     * @param classification null when NSE has none for it: kept as asked, so it is not asked again until it is due
     * @param sectorCode     the catalog's code for NSE's sector, or null when the name matches none of the 22
     */
    void save(long instrumentId, Classification classification, String sectorCode, long nowEpoch);
}
