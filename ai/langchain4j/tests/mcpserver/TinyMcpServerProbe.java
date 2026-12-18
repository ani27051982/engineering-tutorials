package mcpserver;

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
}
