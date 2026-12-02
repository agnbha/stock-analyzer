package com.stockanalyzer.canslim;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code ops/bin/screener-sweep.sh}: the pace it sets and the arguments it turns away. Never reaches screener.in:
 * every run here is refused before a page would be read.
 */
class ScreenerSweepScriptTest {

    private static final Path SCRIPT = Path.of("ops", "bin", "screener-sweep.sh");

    @Test
    @DisplayName("it reads one page every 20 seconds, through the Java client's pacing, as a sweep")
    void pacesTwentySeconds() throws IOException {
        String script = Files.readString(SCRIPT);

        assertTrue(script.contains("INTERVAL_MS=\"${SCREENER_SWEEP_INTERVAL_MS:-20000}\""), "20 s unless told otherwise");
        assertTrue(script.contains("export CANSLIM_SCREENER_REQUEST_INTERVAL_MS=\"$INTERVAL_MS\""),
                "the setting the Java client's pacing reads, for this run only");
        assertTrue(script.contains("profiles --sweep --max-pages \"$PAGES\""));
        assertTrue(script.indexOf("SCREENER_SWEEP_STOP_BY") < script.indexOf("common.sh\""),
                "its arguments are checked before the jar is needed");
        assertTrue(Files.isExecutable(SCRIPT), "run by hand like the other scripts");
    }

    @Test
    @DisplayName("a gap shorter than the 12 seconds screener.in tolerated is refused")
    void refusesAFastPace() throws Exception {
        Result result = run("5", "SCREENER_SWEEP_INTERVAL_MS", "5000");

        assertEquals(2, result.exit(), result.output());
        assertTrue(result.output().contains("at least 12000"), result.output());
    }

    @Test
    @DisplayName("a page count that is not a positive whole number is refused, so 0 never means the whole market")
    void refusesABadPageCount() throws Exception {
        for (String pages : new String[]{"0", "-3", "ten", "1.5"}) {
            Result result = run(pages, "SCREENER_SWEEP_INTERVAL_MS", "20000");
            assertEquals(2, result.exit(), pages + ": " + result.output());
            assertTrue(result.output().contains("Usage"), result.output());
        }
    }

    @Test
    @DisplayName("a stop-by time that is not HH:MM is refused")
    void refusesABadStopBy() throws Exception {
        for (String stopBy : new String[]{"25:00", "15:60", "3pm", "1520"}) {
            Result result = run("5", "SCREENER_SWEEP_STOP_BY", stopBy);
            assertEquals(2, result.exit(), stopBy + ": " + result.output());
            assertTrue(result.output().contains("HH:MM"), result.output());
        }
    }

    @Test
    @DisplayName("a run that starts after its stop-by time reads nothing and succeeds, so a late start is no failure")
    void doesNothingPastTheStopBy(@TempDir Path logs) throws Exception {
        Result result = run("5", Map.of("SCREENER_SWEEP_STOP_BY", "00:00",    // midnight has always passed by now
                "STOCK_ANALYZER_LOG_DIR", logs.toString()));

        assertEquals(0, result.exit(), result.output());
        Path log = logs.resolve("sweep").resolve("sweep-" + LocalDate.now() + ".log");
        assertTrue(Files.readString(log).contains("nothing to read"), "in today's sweep log, not on the screen");
    }

    private record Result(int exit, String output) {
    }

    private static Result run(String pages, String variable, String value) throws Exception {
        return run(pages, Map.of(variable, value));
    }

    private static Result run(String pages, Map<String, String> environment) throws Exception {
        ProcessBuilder builder = new ProcessBuilder("bash", SCRIPT.toString(), pages).redirectErrorStream(true);
        builder.environment().putAll(environment);
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "the script should refuse at once");
        return new Result(process.exitValue(), output);
    }
}
