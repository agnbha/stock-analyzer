package com.stockanalyzer.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** How often, and how many a run, a hand-run {@code profiles} reads the company details of the tracked symbols and of every other one. */
class CompanyProfileSettingsTest {

    @Test
    @DisplayName("the symbols outside the tracked list are read again every three months, fifty pages a run")
    void shippedDefaults() {
        // An environment variable of the same name would outrank the file; a developer's shell has none.
        AppConfig config = AppConfig.load();

        assertEquals(90, config.companyProfileUntrackedRefreshDays());
        assertEquals(50, config.companyProfileUntrackedMaxPagesPerRun());
        assertEquals(1, config.companyProfileRefreshDays(), "the tracked symbols daily, for their filings");
        assertEquals(0, config.companyProfileMaxPagesPerRun(), "all of them, however many are due");
    }

    @Test
    @DisplayName("a run over every tracked company fits in a quarter of an hour at the screener.in pace")
    void theTrackedRoundFitsTheEvening() {
        AppConfig config = AppConfig.load();

        long minutes = config.stockSymbols().size() * config.screenerRequestIntervalMillis() / 60_000;
        assertTrue(minutes <= 15, "the tracked round takes " + minutes + " minutes for "
                + config.stockSymbols().size() + " companies");
    }
}
