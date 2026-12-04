package com.stockanalyzer.ops;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** The weekday database backup: a checked copy a day in data/backups, the newest five kept. */
class DatabaseBackupTest {

    private static final Path SCRIPT = Path.of("ops", "bin", "backup.sh");
    private static final Path PLIST = Path.of("ops", "launchd", "com.stockanalyzer.backup.plist");

    @TempDir
    Path directory;

    private Path db;
    private Path backups;

    @BeforeEach
    void setUp() throws IOException {
        assumeTrue(Stream.of("/usr/bin/sqlite3", "/opt/homebrew/bin/sqlite3", "/usr/local/bin/sqlite3")
                .anyMatch(p -> Files.isExecutable(Path.of(p))), "the sqlite3 command is needed");
        db = directory.resolve("live.db");
        backups = directory.resolve("backups");
        Files.createDirectories(backups);
    }

    @Test
    @DisplayName("a live database, writes still in its WAL, becomes one checked file named for the day")
    void copiesTheLiveDatabase() throws Exception {
        try (Connection live = DriverManager.getConnection("jdbc:sqlite:" + db)) {
            try (Statement s = live.createStatement()) {
                s.execute("PRAGMA journal_mode=WAL");
                s.execute("PRAGMA wal_autocheckpoint=0");
                s.execute("CREATE TABLE trade (id INTEGER PRIMARY KEY, symbol TEXT)");
                s.execute("WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 500) "
                        + "INSERT INTO trade (symbol) SELECT 'ACME' FROM n");
            }
            assertTrue(Files.size(Path.of(db + "-wal")) > 0, "the rows are still in the WAL, as on a live day");

            assertEquals(0, run(Map.of()), log());
        }

        Path copy = backups.resolve("stock-analyzer-" + LocalDate.now() + ".db");
        assertEquals(List.of(copy.getFileName().toString()), names(), "nothing else is left behind");
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + copy + "?open_mode=1");
             Statement s = c.createStatement()) {
            assertEquals(500, scalar(s, "SELECT COUNT(*) FROM trade"));
            assertEquals("delete", text(s, "PRAGMA journal_mode"), "a single file, no WAL beside it");
        }
        assertTrue(log().contains("ok: stock-analyzer-" + LocalDate.now() + ".db"), log());
    }

    @Test
    @DisplayName("the newest five dated copies stay; copies by hand and other files are never touched")
    void keepsTheNewestFive() throws Exception {
        database();
        for (int day = 1; day <= 6; day++) {
            Files.writeString(backups.resolve("stock-analyzer-2020-01-0" + day + ".db"), "old");
        }
        Files.writeString(backups.resolve("stock-analyzer.db.before-repair-0101"), "by hand");
        Files.writeString(backups.resolve("notes.txt"), "mine");

        assertEquals(0, run(Map.of()), log());

        assertEquals(List.of("notes.txt", "stock-analyzer-2020-01-03.db", "stock-analyzer-2020-01-04.db",
                "stock-analyzer-2020-01-05.db", "stock-analyzer-2020-01-06.db", "stock-analyzer-" + LocalDate.now() + ".db",
                "stock-analyzer.db.before-repair-0101"), names());
        assertTrue(log().contains("removed stock-analyzer-2020-01-01.db"), log());

        assertEquals(0, run(Map.of("BACKUP_KEEP", "2")), log());
        assertEquals(List.of("notes.txt", "stock-analyzer-2020-01-06.db", "stock-analyzer-" + LocalDate.now() + ".db",
                "stock-analyzer.db.before-repair-0101"), names(), "a second run the same day replaces the day's copy");
    }

    @Test
    @DisplayName("a copy that cannot be made or checked is thrown away, and every older copy is kept")
    void failureKeepsTheOldCopies() throws Exception {
        Files.writeString(db, "this is not a database, it only has the name of one, and enough bytes to look like a file");
        for (int day = 1; day <= 6; day++) {
            Files.writeString(backups.resolve("stock-analyzer-2020-01-0" + day + ".db"), "old");
        }

        assertEquals(1, run(Map.of()), log());

        assertEquals(6, names().size(), "nothing deleted after a failed copy: " + names());
        assertFalse(names().stream().anyMatch(n -> n.contains(LocalDate.now().toString())), names().toString());
        assertTrue(log().contains("FAILED"), log());
        assertEquals(1, run(Map.of("BACKUP_DB", directory.resolve("missing.db").toString())), log());
    }

    @Test
    @DisplayName("scheduled Monday to Friday at 22:30, after flows.sh's last run of the day")
    void schedule() throws IOException {
        String xml = Files.readString(PLIST);
        Matcher slot = Pattern.compile("<key>Weekday</key><integer>(\\d)</integer><key>Hour</key><integer>(\\d+)</integer>"
                + "<key>Minute</key><integer>(\\d+)</integer>").matcher(xml);
        StringBuilder slots = new StringBuilder();
        while (slot.find()) {
            slots.append(slot.group(1)).append(' ').append(slot.group(2)).append(':').append(slot.group(3)).append(';');
        }
        assertEquals("1 22:30;2 22:30;3 22:30;4 22:30;5 22:30;", slots.toString());
        assertTrue(xml.contains("<string>com.stockanalyzer.backup</string>"));
        assertTrue(xml.contains("/ops/bin/backup.sh</string>"));
        assertTrue(Files.readString(Path.of("ops", "launchd", "com.stockanalyzer.flows.plist"))
                .contains("<integer>22</integer><key>Minute</key><integer>0</integer>"), "flows.sh's last run is 22:00");
    }

    private void database() throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE t (x INTEGER)");
            s.execute("INSERT INTO t VALUES (1)");
        }
    }

    private int run(Map<String, String> env) throws Exception {
        ProcessBuilder builder = new ProcessBuilder("bash", SCRIPT.toString());
        builder.environment().put("BACKUP_DB", db.toString());
        builder.environment().put("BACKUP_DIR", backups.toString());
        builder.environment().put("STOCK_ANALYZER_LOG_DIR", directory.resolve("logs").toString());
        builder.environment().putAll(env);
        builder.redirectErrorStream(true);
        builder.redirectOutput(directory.resolve("run.out").toFile());
        Process process = builder.start();
        assertTrue(process.waitFor(60, TimeUnit.SECONDS), "the backup took too long");
        return process.exitValue();
    }

    private String log() throws IOException {
        Path log = directory.resolve("logs").resolve("backup").resolve("backup-" + LocalDate.now() + ".log");
        return Files.exists(log) ? Files.readString(log, StandardCharsets.UTF_8) : "(no log)";
    }

    private List<String> names() throws IOException {
        try (Stream<Path> files = Files.list(backups)) {
            return files.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    private static long scalar(Statement s, String sql) throws Exception {
        try (ResultSet rs = s.executeQuery(sql)) {
            return rs.getLong(1);
        }
    }

    private static String text(Statement s, String sql) throws Exception {
        try (ResultSet rs = s.executeQuery(sql)) {
            return rs.getString(1);
        }
    }
}
