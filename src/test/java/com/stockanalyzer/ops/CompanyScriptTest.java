package com.stockanalyzer.ops;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code ops/bin/company.sh}, the command Company Details' Fetch buttons show: it runs the one-company read or the
 * concall summary with the credentials loaded as the jobs load them. Runs against a stand-in {@code java} that writes
 * down what it was asked to run, in a copy of the scripts beside a stand-in jar, so nothing reaches screener.in.
 */
class CompanyScriptTest {

    @TempDir
    Path repo;

    private Path called;

    @BeforeEach
    void setUp() throws IOException {
        Path bin = Files.createDirectories(repo.resolve("ops").resolve("bin"));
        for (String script : List.of("company.sh", "common.sh", "dated-logs.sh")) {
            Files.copy(Path.of("ops", "bin", script), bin.resolve(script), StandardCopyOption.REPLACE_EXISTING);
        }
        Files.createDirectories(repo.resolve("target"));
        Files.writeString(repo.resolve("target").resolve("stock-analyzer.jar"), "a stand-in");
        Path fakes = Files.createDirectories(repo.resolve("fakes"));
        Path java = fakes.resolve("java");
        Files.writeString(java, """
                #!/bin/bash
                printf '%s\\n' "$@" > "$FAKE_JAVA_CALLED"
                echo "session=${SCREENER_SESSION_ID:-none}" >> "$FAKE_JAVA_CALLED"
                pwd -P > "$FAKE_JAVA_CALLED.cwd"
                exit "${FAKE_JAVA_EXIT:-0}"
                """);
        Files.setPosixFilePermissions(java, PosixFilePermissions.fromString("rwxr-xr-x"));
        Files.writeString(repo.resolve("env"), "SCREENER_SESSION_ID=made-up-session\n");
        called = repo.resolve("called.txt");
    }

    @Test
    @DisplayName("details reads the one company's page, with the credentials from the env file")
    void details() throws Exception {
        Result result = run(Map.of(), "details", "M&M");

        assertEquals(0, result.exit(), result.output());
        List<String> args = Files.readAllLines(called);
        assertEquals("--enable-native-access=ALL-UNNAMED", args.get(0));
        assertEquals("-cp", args.get(1));
        assertTrue(args.get(2).endsWith("/target/stock-analyzer.jar"), args.get(2));
        assertEquals(List.of("com.stockanalyzer.CanSlimMain", "profiles", "--symbol", "M&M",
                "session=made-up-session"), args.subList(3, args.size()));
    }

    @Test
    @DisplayName("summary reads the concall summary, passes --again and --call along, and keeps the command's exit status")
    void summary() throws Exception {
        Result result = run(Map.of("FAKE_JAVA_EXIT", "3"), "summary", "INFY", "--call", "2026-07", "--again");

        assertEquals(3, result.exit(), "3: the screener.in session needs renewing, as the command says");
        List<String> args = Files.readAllLines(called);
        assertEquals(List.of("com.stockanalyzer.CanSlimMain", "summary", "--symbol", "INFY", "--call", "2026-07",
                "--again", "session=made-up-session"), args.subList(3, args.size()));
    }

    @Test
    @DisplayName("typed in another folder, it still runs in the repo, so the company lands in the repo's database")
    void runsInTheRepoFromAnyFolder() throws Exception {
        // db.url defaults to data/stock-analyzer.db, relative to the working folder: run from the home folder, the read
        // went into a new ~/data/stock-analyzer.db and Company Details, reading the repo's, showed nothing.
        Path elsewhere = Files.createDirectories(repo.resolve("somewhere-else"));

        Result result = run(elsewhere, Map.of(), "details", "INFY");

        assertEquals(0, result.exit(), result.output());
        assertEquals(repo.toRealPath().toString(),
                Files.readString(Path.of(called + ".cwd")).strip());
        assertFalse(Files.exists(elsewhere.resolve("data")), "nothing is made in the folder it was typed in");
    }

    @Test
    @DisplayName("a slip in the command is refused before anything runs")
    void refusals() throws Exception {
        for (String[] arguments : new String[][]{{}, {"details"}, {"fetch", "INFY"}, {"details", "INFY; rm -rf ~"},
                {"details", "-INFY"}, {"details", "INFY", "--again"}}) {
            Result result = run(Map.of(), arguments);
            assertEquals(2, result.exit(), String.join(" ", arguments) + ": " + result.output());
            assertTrue(result.output().contains("Usage:"), result.output());
            assertFalse(Files.exists(called), String.join(" ", arguments) + " ran java");
        }
    }

    private record Result(int exit, String output) {
    }

    private Result run(Map<String, String> environment, String... arguments) throws Exception {
        return run(Path.of("").toAbsolutePath(), environment, arguments);
    }

    /** Runs the script started in {@code folder}, as a command typed in that folder would. */
    private Result run(Path folder, Map<String, String> environment, String... arguments) throws Exception {
        List<String> command = new ArrayList<>(List.of("bash", repo.resolve("ops/bin/company.sh").toString()));
        command.addAll(List.of(arguments));
        ProcessBuilder builder = new ProcessBuilder(command).directory(folder.toFile()).redirectErrorStream(true);
        builder.environment().put("PATH", repo.resolve("fakes") + ":" + System.getenv("PATH"));
        builder.environment().put("STOCK_ANALYZER_ENV", repo.resolve("env").toString());
        builder.environment().put("STOCK_ANALYZER_LOG_DIR", repo.resolve("logs").toString());
        builder.environment().put("FAKE_JAVA_CALLED", called.toString());
        builder.environment().remove("SCREENER_SESSION_ID");
        builder.environment().putAll(environment);
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "the script should finish at once");
        return new Result(process.exitValue(), output);
    }
}
