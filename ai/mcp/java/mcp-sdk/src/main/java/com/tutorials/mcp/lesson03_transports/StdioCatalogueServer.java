package com.tutorials.mcp.lesson03_transports;

import com.tutorials.mcp.catalogue.BookCatalogue;
import com.tutorials.mcp.lesson01_firstserver.CatalogueServer;
import com.tutorials.mcp.support.Json;
import com.tutorials.mcp.support.Quiet;

import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;

/**
 * Lesson 03: the catalogue server as a stand-alone stdio process. A host (Claude Desktop, an IDE,
 * {@link StdioTransportDemo}) launches this class as a child process and talks to it over the
 * child's stdin and stdout.
 *
 * <p>Rule number one of a stdio server: <b>nothing but protocol messages may ever reach stdout</b>.
 * A stray {@code System.out.println}, a logging framework's console appender or a library's banner
 * corrupts the stream and the host drops the connection. Diagnostics go to stderr, which hosts
 * usually capture into a log.
 *
 * @author Animesh Kumar Dubey
 */
public final class StdioCatalogueServer {

    private StdioCatalogueServer() {
    }

    /**
     * Serves the catalogue on this process's stdin/stdout until the host closes it.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        Quiet.logging();
        System.err.println("library-catalogue: stdio server starting (diagnostics go to stderr)");
        McpSyncServer server = CatalogueServer.build(
                McpServer.sync(new StdioServerTransportProvider(Json.mapper())), new BookCatalogue());
        // The host ends a stdio server by closing stdin and, after a grace period, sending SIGTERM.
        Runtime.getRuntime().addShutdownHook(new Thread(server::closeGracefully, "mcp-shutdown"));
        // The transport's reader and writer threads are non-daemon: they keep the JVM alive.
    }
}
