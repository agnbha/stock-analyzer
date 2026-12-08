package com.stockanalyzer.store;

import com.stockanalyzer.canslim.CompanyProfile;

import java.util.Optional;
import java.util.Set;

/** The company profiles read from screener.in, one per instrument, for the dashboards. */
public interface CompanyProfileRepository {

    /** Replaces everything stored for the company with this reading, quarters and shareholding included. */
    void save(long instrumentId, CompanyProfile profile, long fetchedAtEpoch);

    /** Records that the page was read and had nothing on the company, so it is not asked again until stale. */
    void saveEmpty(long instrumentId, long fetchedAtEpoch);

    /** A listing, as {@code SYMBOL@EXCHANGE}, for each company of the segment whose page puts it in the sector
     * (named as table {@code sector} names it) with a market capitalisation above this, in rupees crore. */
    Set<String> listingsInSector(String sector, String segment, double aboveMarketCapCr);

    /** When the company's page was last read, if ever. */
    Optional<Long> fetchedAt(long instrumentId);
}
