package com.stockanalyzer.intraday;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import com.stockanalyzer.store.CalendarRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FileHolidaySourceTest {

    @Test
    @DisplayName("the shipped holiday file parses, comment lines and all")
    void shippedFileParses() {
        FileHolidaySource source = FileHolidaySource.fromClasspath("nse-holidays-2026.txt");

        assertTrue(source.holidays().contains(LocalDate.of(2026, 1, 26)), "Republic Day");
        assertTrue(source.holidays().contains(LocalDate.of(2026, 10, 2)), "Gandhi Jayanti");
        assertEquals(LocalDate.of(2026, 12, 25), source.coveredUntil().orElseThrow());
    }

    @Test
    @DisplayName("the festival holidays that move every year are in the shipped list, not just the fixed national ones")
    void shippedFileHasTheFestivalHolidays() {
        FileHolidaySource source = FileHolidaySource.fromClasspath("nse-holidays-2026.txt");

        assertTrue(source.holidays().contains(LocalDate.of(2026, 3, 3)), "Holi");
        assertTrue(source.holidays().contains(LocalDate.of(2026, 10, 20)), "Dussehra");
        assertTrue(source.holidays().contains(LocalDate.of(2026, 11, 10)), "Diwali-Balipratipada");
        assertTrue(source.holidays().contains(LocalDate.of(2026, 11, 24)), "Guru Nanak Jayanti");
        assertEquals(20, source.holidays().size(), "NSE lists twenty equity holidays for 2026");
    }

    @Test
    @DisplayName("the next weekday holiday is not a trading day, so the daemon stays out of it")
    void calendarSkipsTheNextHoliday() {
        FileHolidaySource source = FileHolidaySource.fromClasspath("nse-holidays-2026.txt");
        DefaultTradingCalendar calendar = new DefaultTradingCalendar(source, new CalendarRepository() {
            @Override
            public void markNonTrading(LocalDate date, String reason) {
            }

            @Override
            public java.util.Set<LocalDate> nonTradingDays(LocalDate from, LocalDate to) {
                return java.util.Set.of();
            }

            @Override
            public java.util.Set<LocalDate> datesWithTradingEvidence(LocalDate from, LocalDate to) {
                return java.util.Set.of();
            }
        });

        assertFalse(calendar.isTradingDay(LocalDate.of(2026, 11, 10)), "Diwali-Balipratipada, a Tuesday");
        assertTrue(calendar.isTradingDay(LocalDate.of(2026, 11, 9)), "the Monday before it");
        assertFalse(calendar.isTradingDay(LocalDate.of(2026, 11, 8)), "a Sunday");
    }

    @Test
    @DisplayName("2027: NSE's circular NSE/CMTR/78111, ten weekday holidays and nine on a weekend")
    void shipped2027() {
        FileHolidaySource source = FileHolidaySource.fromClasspath("nse-holidays-2027.txt");

        assertEquals(19, source.holidays().size());
        assertEquals(10, source.holidays().stream()
                .filter(d -> d.getDayOfWeek().getValue() <= 5).count(), "the weekday holidays");
        for (LocalDate day : java.util.List.of(LocalDate.of(2027, 1, 26), LocalDate.of(2027, 3, 10),
                LocalDate.of(2027, 3, 22), LocalDate.of(2027, 3, 26), LocalDate.of(2027, 4, 14),
                LocalDate.of(2027, 4, 15), LocalDate.of(2027, 4, 19), LocalDate.of(2027, 5, 17),
                LocalDate.of(2027, 6, 16), LocalDate.of(2027, 10, 29))) {
            assertTrue(source.holidays().contains(day), day.toString());
        }
        assertEquals(LocalDate.of(2027, 12, 25), source.coveredUntil().orElseThrow());
    }

    @Test
    @DisplayName("the configured files are read together: 2026's last holiday stays while 2027's are added")
    void configuredFilesReadTogether() throws java.io.IOException {
        java.util.Properties properties = new java.util.Properties();
        try (var in = getClass().getClassLoader().getResourceAsStream("application.properties")) {
            properties.load(in);
        }
        String files = properties.getProperty("alerts.holidays.file").trim();
        assertEquals(files, com.stockanalyzer.config.AppConfig.load().holidaysFile(), "what the daemon reads");
        FileHolidaySource source = FileHolidaySource.fromClasspath(files);

        assertTrue(source.holidays().contains(LocalDate.of(2026, 12, 25)), "Christmas 2026");
        assertTrue(source.holidays().contains(LocalDate.of(2027, 1, 26)), "Republic Day 2027");
        assertEquals(39, source.holidays().size());
        assertEquals(LocalDate.of(2027, 12, 25), source.coveredUntil().orElseThrow());
        assertEquals(source.holidays(), FileHolidaySource.fromClasspath(" nse-holidays-2026.txt , no-such.txt,"
                + "nse-holidays-2027.txt ").holidays(), "spaces ignored, a missing file skipped");
    }

    @Test
    @DisplayName("a missing file degrades to weekends only rather than failing startup")
    void missingFileIsNotFatal() {
        FileHolidaySource source = FileHolidaySource.fromClasspath("no-such-holidays.txt");

        assertTrue(source.holidays().isEmpty());
        assertTrue(source.coveredUntil().isEmpty());
    }
}
