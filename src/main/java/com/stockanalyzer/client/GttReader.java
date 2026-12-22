package com.stockanalyzer.client;

import java.math.BigDecimal;
import java.util.List;

/** Reads an account's GTTs (Groww's smart orders of the GTT kind). Reads only: it never sets, changes or cancels one. */
public interface GttReader {

    /** Every GTT of the account still waiting for its trigger, in the cash segment. */
    List<Gtt> activeGtts();

    /**
     * One GTT as Groww lists it.
     *
     * @param triggerDirection DOWN fires when the price falls to the trigger (a stop-loss when it sells), UP when it rises
     * @param limitPrice       the order's price once triggered; null for a market order
     */
    record Gtt(String id, String symbol, String exchange, int quantity, BigDecimal triggerPrice,
               String triggerDirection, String transactionType, String orderType, BigDecimal limitPrice,
               String createdAt, String updatedAt, String expireAt) {
    }
}
