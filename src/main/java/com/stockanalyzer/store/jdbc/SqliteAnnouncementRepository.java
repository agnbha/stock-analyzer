package com.stockanalyzer.store.jdbc;

import com.stockanalyzer.announcements.Announcement;
import com.stockanalyzer.announcements.AnnouncementMarker.Marker;
import com.stockanalyzer.store.AnnouncementRepository;
import com.stockanalyzer.store.Database;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

public final class SqliteAnnouncementRepository implements AnnouncementRepository {

    private final Database database;
    private final ZoneId zone;

    /** @param zone the exchange's time zone: an announcement's day is its date there */
    public SqliteAnnouncementRepository(Database database, ZoneId zone) {
        this.database = database;
        this.zone = zone;
    }

    @Override
    public Map<LocalDate, Long> daysRead() {
        return database.read(connection -> {
            Map<LocalDate, Long> read = new HashMap<>();
            try (PreparedStatement select = connection.prepareStatement("SELECT day, read_at FROM nse_announcement_day");
                 ResultSet rs = select.executeQuery()) {
                while (rs.next()) {
                    read.put(LocalDate.parse(rs.getString(1)), rs.getLong(2));
                }
            }
            return read;
        });
    }

    @Override
    public void saveDay(LocalDate day, List<Marked> announcements, long nowEpoch) {
        database.inTransaction(connection -> {
            try (PreparedStatement upsert = connection.prepareStatement("""
                    INSERT INTO nse_announcement (seq_id, symbol, company, isin, category, announced_at, day, one_liner,
                                                  summary, file_url, file_size, marker, marker_reason, fetched_at)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                    ON CONFLICT(seq_id) DO UPDATE SET
                      symbol = excluded.symbol, company = excluded.company, isin = excluded.isin,
                      category = excluded.category, announced_at = excluded.announced_at, day = excluded.day,
                      one_liner = excluded.one_liner, summary = COALESCE(excluded.summary, nse_announcement.summary),
                      file_url = COALESCE(excluded.file_url, nse_announcement.file_url),
                      file_size = COALESCE(excluded.file_size, nse_announcement.file_size),
                      marker = excluded.marker, marker_reason = excluded.marker_reason, fetched_at = excluded.fetched_at""")) {
                for (Marked marked : announcements) {
                    Announcement a = marked.announcement();
                    upsert.setString(1, a.seqId());
                    upsert.setString(2, a.symbol());
                    upsert.setString(3, a.company());
                    upsert.setString(4, a.isin());
                    upsert.setString(5, a.category());
                    upsert.setLong(6, a.announcedAt());
                    upsert.setString(7, Instant.ofEpochSecond(a.announcedAt()).atZone(zone).toLocalDate().toString());
                    upsert.setString(8, a.oneLiner());
                    upsert.setString(9, a.summary());
                    upsert.setString(10, a.fileUrl());
                    upsert.setString(11, a.fileSize());
                    upsert.setInt(12, marked.marker().value());
                    upsert.setString(13, marked.marker().reason());
                    upsert.setLong(14, nowEpoch);
                    upsert.addBatch();
                }
                upsert.executeBatch();
            }
            try (PreparedStatement read = connection.prepareStatement(
                    "INSERT OR REPLACE INTO nse_announcement_day (day, read_at, announcements) VALUES (?,?,?)")) {
                read.setString(1, day.toString());
                read.setLong(2, nowEpoch);
                read.setInt(3, announcements.size());
                read.executeUpdate();
            }
        });
    }

    @Override
    public int remark(BiFunction<String, String, Marker> marker) {
        int[] changed = {0};
        database.inTransaction(connection -> {
            record Held(String seqId, String category, String text, int marker, String reason) {
            }
            List<Held> held = new ArrayList<>();
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT seq_id, category, COALESCE(summary, one_liner), marker, marker_reason FROM nse_announcement");
                 ResultSet rs = select.executeQuery()) {
                while (rs.next()) {
                    held.add(new Held(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getString(5)));
                }
            }
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE nse_announcement SET marker = ?, marker_reason = ? WHERE seq_id = ?")) {
                for (Held h : held) {
                    Marker now = marker.apply(h.category(), h.text());
                    if (now.value() != h.marker() || !now.reason().equals(h.reason())) {
                        update.setInt(1, now.value());
                        update.setString(2, now.reason());
                        update.setString(3, h.seqId());
                        update.addBatch();
                        if (now.value() != h.marker()) {
                            changed[0]++;
                        }
                    }
                }
                update.executeBatch();
            }
        });
        return changed[0];
    }
}
