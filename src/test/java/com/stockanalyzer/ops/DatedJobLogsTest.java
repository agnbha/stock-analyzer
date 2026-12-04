package com.stockanalyzer.ops;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The evening batch, the sweep and the market-day daemon each keep dated logs in a folder of their own
 * ({@code logs/<job>/<job>-YYYY-MM-DD.log} and {@code .err.log}); {@code ops/bin/dated-logs.sh} is what opens them.
 */
class DatedJobLogsTest {

    private static final Path OPS = Path.of("ops");

    @Test
    @DisplayName("standard output and standard error go to a dated pair in the job's own folder")
    void writesADatedPair(@TempDir Path logs) throws Exception {
        run(logs, "demo");

        Path folder = logs.resolve("demo");
        assertEquals("to-out\n", Files.readString(folder.resolve("demo-" + LocalDate.now() + ".log")));
        assertEquals("to-err\n", Files.readString(folder.resolve("demo-" + LocalDate.now() + ".err.log")));
    }

    @Test
    @DisplayName("a second run on the same day adds to the day's files, it does not truncate them")
    void appends(@TempDir Path logs) throws Exception {
        run(logs, "demo");
        run(logs, "demo");

        assertEquals("to-out\nto-out\n", Files.readString(logs.resolve("demo").resolve("demo-" + LocalDate.now() + ".log")));
    }

    @Test
    @DisplayName("two jobs never share a folder or a file")
    void jobsAreKeptApart(@TempDir Path logs) throws Exception {
        run(logs, "evening");
        run(logs, "sweep");

        assertTrue(Files.exists(logs.resolve("evening").resolve("evening-" + LocalDate.now() + ".log")));
        assertTrue(Files.exists(logs.resolve("sweep").resolve("sweep-" + LocalDate.now() + ".log")));
        try (var top = Files.list(logs)) {
            assertEquals(List.of("evening", "sweep"), top.map(p -> p.getFileName().toString()).sorted().toList(),
                    "nothing loose in the logs folder");
        }
    }

    @Test
    @DisplayName("the four jobs open their logs through it, under their own names")
    void theJobsUseIt() throws IOException {
        assertTrue(Files.readString(OPS.resolve("bin/evening.sh")).contains("use_dated_logs evening\n"));
        assertTrue(Files.readString(OPS.resolve("bin/market-day.sh")).contains("use_dated_logs market-day always\n"),
                "the daemon's live view redirects even from a terminal");
        assertTrue(Files.readString(OPS.resolve("bin/screener-sweep.sh")).contains("use_dated_logs sweep\n"));
        assertTrue(Files.readString(OPS.resolve("bin/announcements.sh")).contains("use_dated_logs announcements\n"));
        assertTrue(Files.readString(OPS.resolve("bin/backup.sh")).contains("use_dated_logs backup\n"));
        String common = Files.readString(OPS.resolve("bin/common.sh"));
        assertTrue(common.contains("dated-logs.sh"), "common.sh brings the helper in for every job");
        assertFalse(common.contains("LOG_DIR=\"$REPO_ROOT/logs\""), "the logs folder is set in one place");
    }

    @Test
    @DisplayName("launchd's catch-all log for each of the four is in that job's folder, not loose in logs/")
    void launchdFallbacksAreInTheJobFolders() throws IOException {
        assertFallback("evening", "evening");
        assertFallback("marketday", "market-day");
        assertFallback("sweep", "sweep");
        assertFallback("announcements", "announcements");
        assertFallback("backup", "backup");
    }

    private static void assertFallback(String plist, String folder) throws IOException {
        String xml = Files.readString(OPS.resolve("launchd/com.stockanalyzer." + plist + ".plist"));
        assertTrue(xml.contains("/logs/" + folder + "/launchd.log</string>"), plist + " should log to logs/" + folder + "/");
        assertFalse(xml.matches("(?s).*/logs/[^/<]+\\.log</string>.*"), plist + " still has a loose log in logs/");
    }

    /** Sources the helper the way a job does and prints one line on each stream. */
    private static void run(Path logs, String job) throws Exception {
        ProcessBuilder builder = new ProcessBuilder("bash", "-c",
                "source ops/bin/dated-logs.sh; use_dated_logs " + job + "; echo to-out; echo to-err >&2")
                .redirectErrorStream(true);
        builder.environment().put("STOCK_ANALYZER_LOG_DIR", logs.toString());
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(30, TimeUnit.SECONDS));
        assertEquals(0, process.exitValue(), output);
        assertEquals("", output, "nothing reaches the screen once the logs are open (not a terminal here)");
    }
}
