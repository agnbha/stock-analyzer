package com.stockanalyzer.announcements;

import com.stockanalyzer.client.TokenBucketRateLimiter.Sleeper;
import com.stockanalyzer.markets.MarketDataException;
import com.stockanalyzer.store.AnnouncementRepository;
import com.stockanalyzer.store.AnnouncementRepository.Marked;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Keeps NSE's corporate announcements of the last few months, reading a day's list at a time. Run every hour: each run
 * reads today's list again (new filings come all day), and any earlier day that has not been read since it ended, so a
 * run missed (the machine asleep, NSE unreachable) is made up by the next, and the first run reads the whole archive.
 * A day counts as read once a read of it began after 06:00 the next morning, by when the evening's late filings are in;
 * yesterday is read again until then.
 *
 * <p>Today first, then back from yesterday, a request every {@link Pace#pause()}; a run stops after a few failures in a
 * row and leaves the days not read for the next.
 */
public final class AnnouncementPoller {

    private static final Logger log = LoggerFactory.getLogger(AnnouncementPoller.class);
    /** A day's list is complete once read after this hour of the next day. */
    static final LocalTime SETTLED = LocalTime.of(6, 0);

    /**
     * @param pause              between two requests
     * @param maxFailuresInARow  failures in a row after which a run stops
     */
    public record Pace(Duration pause, int maxFailuresInARow) {
    }

    /**
     * @param daysDue       the days that needed reading
     * @param daysRead      the days read this run
     * @param announcements the announcements in them
     * @param failures      days that could not be read
     * @param stopped       whether the run gave up after failures in a row
     */
    public record Result(int daysDue, int daysRead, int announcements, int failures, boolean stopped) {
    }

    @FunctionalInterface
    public interface Source {
        List<Announcement> day(LocalDate day);
    }

    private final Source source;
    private final AnnouncementRepository repository;
    private final AnnouncementMarker marker;
    private final Clock clock;
    private final ZoneId zone;
    private final Pace pace;
    private final Sleeper sleeper;

    public AnnouncementPoller(Source source, AnnouncementRepository repository, AnnouncementMarker marker, Clock clock,
                              ZoneId zone, Pace pace, Sleeper sleeper) {
        this.source = source;
        this.repository = repository;
        this.marker = marker;
        this.clock = clock;
        this.zone = zone;
        this.pace = pace;
        this.sleeper = sleeper;
    }

    /** @param days how many days to keep up to date, today included */
    public Result poll(int days) {
        LocalDate today = LocalDate.now(clock.withZone(zone));
        Map<LocalDate, Long> read = repository.daysRead();
        List<LocalDate> due = new ArrayList<>();
        for (int back = 0; back < days; back++) {
            LocalDate day = today.minusDays(back);
            long settledAt = day.plusDays(1).atTime(SETTLED).atZone(zone).toEpochSecond();
            if (read.getOrDefault(day, Long.MIN_VALUE) < settledAt) {
                due.add(day);
            }
        }
        log.info("NSE announcements: {} of the last {} days to read", due.size(), days);

        int daysRead = 0;
        int announcements = 0;
        int failures = 0;
        int failuresInARow = 0;
        boolean stopped = false;
        for (int i = 0; i < due.size(); i++) {
            LocalDate day = due.get(i);
            if (i > 0) {
                sleeper.sleepMillis(pace.pause().toMillis());
            }
            long startedAt = clock.instant().getEpochSecond();
            List<Announcement> list;
            try {
                list = source.day(day);
            } catch (MarketDataException e) {
                failures++;
                failuresInARow++;
                log.warn("NSE announcements: {} not read ({} in a row): {}", day, failuresInARow, e.getMessage());
                if (failuresInARow >= pace.maxFailuresInARow()) {
                    stopped = true;
                    log.warn("NSE announcements: stopping; {} days left for the next run", due.size() - i - 1);
                    break;
                }
                continue;
            }
            failuresInARow = 0;
            List<Marked> marked = new ArrayList<>(list.size());
            for (Announcement a : list) {
                marked.add(new Marked(a, marker.mark(a.category(), a.summary() != null ? a.summary() : a.oneLiner())));
            }
            // Stamped with when the read began: a filing made while it ran is in the next read.
            repository.saveDay(day, marked, startedAt);
            daysRead++;
            announcements += list.size();
            if (daysRead % 10 == 0) {
                log.info("NSE announcements: {} of {} days read, {} announcements", daysRead, due.size(), announcements);
            }
        }
        return new Result(due.size(), daysRead, announcements, failures, stopped);
    }
}
