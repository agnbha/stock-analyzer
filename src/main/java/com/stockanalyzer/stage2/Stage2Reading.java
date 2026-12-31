package com.stockanalyzer.stage2;

/**
 * A Stage 2 stock in one scan: its measures, its ranks by MDT and MDT30 among the stocks read (1 the highest), and where
 * it stands against its EMAs.
 */
public record Stage2Reading(Stage2Analyzer.Measures measures, int mdtRank, int mdt30Rank,
                            Stage2Analyzer.Standing standing) {

    public Stage2Signal signal() {
        return standing.signal();
    }
}
