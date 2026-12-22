package com.stockanalyzer.store;

import com.stockanalyzer.client.GttReader;

import java.time.LocalDate;
import java.util.List;

/**
 * The evening's stops for the held shares ({@code stop_suggestion}) and the sell GTTs each account has set at Groww
 * ({@code gtt_reading}, {@code gtt_read}), which the Watchlist page sets side by side.
 */
public interface StopLossRepository {

    /** Keeps the stops worked out after one session; a stop already kept for the same account, stock and session is replaced. */
    void saveSuggestions(List<StoredStop> stops);

    /** The account's active GTTs as just read: they replace the ones kept from its last reading. */
    void replaceGtts(String profile, List<GttReader.Gtt> gtts, long readAtEpoch);

    /** A reading of the account's GTTs that failed: the ones kept from its last good reading stay, marked by this. */
    void gttReadFailed(String profile, String problem, long attemptedAtEpoch);

    /**
     * One holding's stop for the session after {@code sessionDate}, with the close it was worked out from and the GTT
     * prices to set for it.
     */
    record StoredStop(String profile, String symbol, LocalDate sessionDate, LocalDate nextSession, double quantity,
                      double close, double stop, double triggerPrice, double limitPrice, String basis) {
    }
}
