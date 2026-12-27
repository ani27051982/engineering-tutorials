package mcpserver;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Exposes {@link TinyMcpServer}'s request handler to tests in other packages without making it
 * part of the server's public surface.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class TinyMcpServerProbe {

    private TinyMcpServerProbe() {
    }

    public static JsonNode handle(JsonNode request) {
        return TinyMcpServer.handle(request);
    }

    /** What the server writes to stdout when it reads these lines from stdin. */
    public static List<String> serve(String... lines) throws IOException {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        TinyMcpServer.serve(new BufferedReader(new StringReader(String.join("\n", lines))),
                new PrintStream(stdout, true, StandardCharsets.UTF_8));
        return stdout.toString(StandardCharsets.UTF_8).lines().toList();
    }
}
