package com.tutorials.mcp.lesson01_firstserver;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

import com.tutorials.mcp.catalogue.BookCatalogue;
import com.tutorials.mcp.support.Json;

import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;

/**
 * Talks to the catalogue server with hand-written JSON-RPC lines, no MCP client involved.
 *
 * <p>The server runs on the SDK's real {@link StdioServerTransportProvider}, but its stdin/stdout are
 * in-process pipes instead of the process's own streams. Writing the protocol by hand once is the
 * fastest way to see that MCP is "just" JSON-RPC 2.0: one JSON object per line, requests with an
 * {@code id}, notifications without one, and a mandatory handshake before anything else.
 *
 * @author Animesh Kumar Dubey
 */
public final class RawJsonRpcSession implements AutoCloseable {

    private static final int PIPE_SIZE = 1 << 20;

    private final OutputStream toServer;

    private final BufferedReader fromServer;

    private final McpSyncServer server;

    /**
     * Starts the catalogue server on a pair of pipes.
     *
     * @param catalogue the catalogue the server exposes
     */
    public RawJsonRpcSession(BookCatalogue catalogue) {
        try {
            PipedInputStream serverIn = new PipedInputStream(PIPE_SIZE);
            this.toServer = new PipedOutputStream(serverIn);
            PipedInputStream clientIn = new PipedInputStream(PIPE_SIZE);
            PipedOutputStream serverOut = new PipedOutputStream(clientIn);
            this.fromServer = new BufferedReader(new InputStreamReader(clientIn, StandardCharsets.UTF_8));
            var provider = new StdioServerTransportProvider(Json.mapper(), serverIn, serverOut);
            this.server = CatalogueServer.build(McpServer.sync(provider), catalogue);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Sends a request line and blocks for the next line the server writes (its response).
     *
     * @param jsonLine one JSON-RPC request, no newline
     * @return the response line
     */
    public String request(String jsonLine) {
        send(jsonLine);
        try {
            String line = fromServer.readLine();
            if (line == null) {
                throw new IllegalStateException("server closed the stream");
            }
            return line;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Sends a notification line; notifications never get a response.
     *
     * @param jsonLine one JSON-RPC notification, no newline
     */
    public void notify(String jsonLine) {
        send(jsonLine);
    }

    private void send(String jsonLine) {
        try {
            // Newline-delimited framing: a message must not contain a raw newline.
            toServer.write((jsonLine + "\n").getBytes(StandardCharsets.UTF_8));
            toServer.flush();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void close() {
        try {
            toServer.close(); // EOF on the server's stdin ends its session, as when a host exits
        } catch (IOException ignored) {
            // already closed
        }
        server.closeGracefully();
    }
}
