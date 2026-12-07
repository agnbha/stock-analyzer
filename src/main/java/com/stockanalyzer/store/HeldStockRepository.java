package com.stockanalyzer.store;

import java.util.List;

/**
 * What the accounts hold now ({@code v_held_now}): Groww's latest holdings reading for each account, with the fills
 * since. The open-position table worked out from the fills alone is no record of this, as the fills start when the
 * journal does and miss any day nobody imported.
 */
public interface HeldStockRepository {

    /** The stocks held now, by the accounts this repository sees, in symbol order. */
    List<HeldStock> heldNow();

    /**
     * @param averageCost what a share cost on average: Groww's figure, with delivery bought since averaged in
     */
    record HeldStock(String profile, String symbol, double quantity, double averageCost) {
    }
}
