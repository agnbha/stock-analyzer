package com.stockanalyzer.store;

import com.stockanalyzer.announcements.Announcement;
import com.stockanalyzer.announcements.AnnouncementMarker.Marker;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

/** NSE's corporate announcements, each with its green or red mark, and when each day's list was last read. */
public interface AnnouncementRepository {

    /** When each day's list was last read, epoch seconds, by day. */
    Map<LocalDate, Long> daysRead();

    /**
     * Stores a day's list as read at {@code nowEpoch}: each announcement replaces what was held for it, except that a
     * summary NSE gave before is kept if it gives none now.
     *
     * @param day the day asked for, in the exchange's time zone
     */
    void saveDay(LocalDate day, List<Marked> announcements, long nowEpoch);

    /**
     * Marks every announcement held again, from its subject and its summary (or its one line when it has none); for
     * when the rules change. Returns how many marks changed.
     */
    int remark(BiFunction<String, String, Marker> marker);

    /** An announcement with its mark. */
    record Marked(Announcement announcement, Marker marker) {
    }
}
