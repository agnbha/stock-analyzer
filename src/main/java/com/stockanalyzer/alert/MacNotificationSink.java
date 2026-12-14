package com.stockanalyzer.alert;

import com.stockanalyzer.model.Alert;
import com.stockanalyzer.model.AlertSeverity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Desktop notification. Filtered by severity, so only what is worth interrupting
 * for leaves the terminal; {@code URGENT} also plays a sound.
 *
 * <p>Where terminal-notifier is installed, the banner opens a page when clicked:
 * the Setups page with the alert's stock charted, or the page as it is for an
 * alert about no one stock. osascript cannot do that: its banner belongs to
 * Script Editor, and clicking it opens Script Editor. So osascript is only the
 * fallback, used where terminal-notifier is missing. Either way macOS shows
 * nothing until the app posting it (terminal-notifier or Script Editor) is
 * allowed to send notifications (System Settings > Notifications).
 * The sound is played by {@code afplay} instead of by the notification
 * ({@code sound name}): a banner can show with its own sound switched off, and a
 * sell target is not something to miss. A failed or hung command is logged
 * rather than thrown, because the alert has already been recorded and printed by then.
 */
public final class MacNotificationSink implements AlertSink {

    private static final Logger log = LoggerFactory.getLogger(MacNotificationSink.class);

    /** Played for an URGENT alert; part of macOS, so there is nothing to install. */
    static final String URGENT_SOUND_FILE = "/System/Library/Sounds/Glass.aiff";
    private static final long OSASCRIPT_TIMEOUT_SECONDS = 10;

    private final AlertSeverity minimumSeverity;
    private final Optional<Path> notifier;
    private final String link;
    private final Consumer<List<String>> launcher;

    /**
     * @param notifier terminal-notifier's path; where nothing runnable is there, the banner is osascript's
     * @param link     the page a click opens; {@code var-symbol} is added for an alert about one stock
     */
    public MacNotificationSink(AlertSeverity minimumSeverity, String notifier, String link) {
        this(minimumSeverity, runnable(notifier), link, MacNotificationSink::launch);
    }

    /** osascript's banner, which opens nothing when clicked. */
    MacNotificationSink(AlertSeverity minimumSeverity, Consumer<List<String>> launcher) {
        this(minimumSeverity, Optional.empty(), "", launcher);
    }

    MacNotificationSink(AlertSeverity minimumSeverity, Optional<Path> notifier, String link,
                        Consumer<List<String>> launcher) {
        this.minimumSeverity = minimumSeverity;
        this.notifier = notifier;
        this.link = link == null ? "" : link.strip();
        this.launcher = launcher;
    }

    static Optional<Path> runnable(String notifier) {
        if (notifier == null || notifier.isBlank()) {
            return Optional.empty();
        }
        Path path = Path.of(notifier.strip());
        if (Files.isExecutable(path)) {
            return Optional.of(path);
        }
        log.info("No terminal-notifier at {}, so a desktop banner opens nothing when clicked "
                + "(brew install terminal-notifier, or set alerts.desktop.notifier)", path);
        return Optional.empty();
    }

    /** True where osascript exists; the other platforms have no desktop channel to offer. */
    public static boolean supportedHere() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
    }

    @Override
    public void publish(Alert alert) {
        if (alert.severity().ordinal() < minimumSeverity.ordinal()) {
            return;
        }
        if (alert.severity() == AlertSeverity.URGENT) {
            try {
                launcher.accept(List.of("afplay", URGENT_SOUND_FILE));
            } catch (RuntimeException e) {
                log.warn("Could not play the alert sound: {}", e.getMessage());
            }
        }
        launcher.accept(notifier.map(path -> command(path, alert, link))
                .orElseGet(() -> List.of("osascript", "-e", script(alert))));
    }

    /** terminal-notifier's banner, which opens {@link #linkFor} when clicked. */
    static List<String> command(Path notifier, Alert alert, String link) {
        List<String> command = new ArrayList<>(List.of(notifier.toString(),
                "-title", argument(title(alert)), "-message", argument(alert.message())));
        String page = linkFor(alert, link);
        if (!page.isEmpty()) {
            command.add("-open");
            command.add(page);
        }
        return List.copyOf(command);
    }

    /** The page for this alert: the stock charted where there is one, the page as it is otherwise. */
    static String linkFor(Alert alert, String link) {
        if (link == null || link.isBlank()) {
            return "";
        }
        String page = link.strip();
        if (alert.symbol() == null || alert.symbol().isBlank()) {
            return page;
        }
        return page + (page.contains("?") ? "&" : "?") + "var-symbol="
                + URLEncoder.encode(alert.symbol().strip(), StandardCharsets.UTF_8);
    }

    static String script(Alert alert) {
        StringBuilder script = new StringBuilder("display notification ")
                .append(quote(alert.message()))
                .append(" with title ").append(quote(title(alert)));
        return script.toString();
    }

    private static String title(Alert alert) {
        return alert.symbol() == null ? alert.title() : alert.symbol() + " - " + alert.title();
    }

    /**
     * terminal-notifier reads its arguments as defaults, where a value starting with a dash is taken
     * for an option and one starting with a bracket or quote for a list or dictionary; an invisible
     * zero-width space in front keeps such a value plain text.
     */
    static String argument(String value) {
        String text = value == null ? "" : value;
        return !text.isEmpty() && "-([{<\"'".indexOf(text.charAt(0)) >= 0 ? "\u200B" + text : text;
    }

    static void launch(List<String> command) {
        try {
            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            process.onExit()
                    .orTimeout(OSASCRIPT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .whenComplete((finished, failure) -> {
                        if (failure != null) {
                            process.destroyForcibly();
                            log.warn("Desktop alert command {} gave up after {}s", command.getFirst(), OSASCRIPT_TIMEOUT_SECONDS);
                        } else if (finished.exitValue() != 0) {
                            log.warn("Desktop notification failed ({} exit {}): {}",
                                    command.getFirst(), finished.exitValue(), output(finished));
                        }
                    });
        } catch (IOException e) {
            log.warn("Could not post desktop notification ({}): {}", command.getFirst(), e.getMessage());
        }
    }

    private static String output(Process finished) {
        try {
            return new String(finished.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            return "(no output: " + e.getMessage() + ")";
        }
    }

    private static String quote(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
