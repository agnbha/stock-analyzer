package com.stockanalyzer.ops;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The dashboards read the whole trading database, so Grafana must not listen on the network unless asked to. */
class GrafanaLaunchTest {

    private static final Path SCRIPT = Path.of("grafana", "run-local.sh");

    @Test
    @DisplayName("run-local.sh makes Grafana listen on this Mac only, in the [server] section it writes")
    void listensOnLoopbackOnly() throws IOException {
        String script = Files.readString(SCRIPT);

        assertTrue(script.contains("[server]\nhttp_addr = 127.0.0.1\nhttp_port = 3000\n"), "loopback, beside the port");
        assertFalse(script.contains("http_addr = 0.0.0.0"), "listening on every interface is opt-in, not the default");
    }

    @Test
    @DisplayName("how to share it, and the opt-out, are written down next to the setting")
    void documented() throws IOException {
        String script = Files.readString(SCRIPT);
        String readme = Files.readString(Path.of("grafana", "README.md"));

        assertTrue(script.contains("GF_SERVER_HTTP_ADDR=0.0.0.0"), "the environment override is named in the script");
        assertTrue(readme.contains("## Sharing it with someone else"));
        assertTrue(readme.contains("serve --bg 3000"), "the Tailscale step that publishes it");
        assertTrue(readme.contains("Viewer"), "what role to give a person it is shared with");
    }
}
