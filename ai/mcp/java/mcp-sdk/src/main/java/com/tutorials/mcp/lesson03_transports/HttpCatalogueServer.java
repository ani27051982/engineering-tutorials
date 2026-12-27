package com.tutorials.mcp.lesson03_transports;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.List;
import java.util.function.Function;

import org.apache.catalina.Context;
import org.apache.catalina.LifecycleException;
import org.apache.catalina.Wrapper;
import org.apache.catalina.connector.Connector;
import org.apache.catalina.startup.Tomcat;

import com.tutorials.mcp.catalogue.BookCatalogue;
import com.tutorials.mcp.lesson01_firstserver.CatalogueServer;
import com.tutorials.mcp.support.Json;
import com.tutorials.mcp.support.Quiet;

import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.DefaultServerTransportSecurityValidator;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;

/**
 * Lesson 03: the catalogue server on the <b>Streamable HTTP</b> transport, hosted by embedded Tomcat
 * on {@code 127.0.0.1} and a free port.
 *
 * <p>The SDK ships the transport as a plain servlet,
 * {@link HttpServletStreamableServerTransportProvider}: one endpoint ({@code /mcp}) that takes
 * JSON-RPC in {@code POST} bodies, answers with JSON or an SSE stream, keeps a session per client
 * ({@code Mcp-Session-Id} header) and ends it on {@code DELETE}. Any servlet container can host it;
 * Spring's WebMVC/WebFlux variants are the same idea (see the spring-ai-mcp module).
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpCatalogueServer implements AutoCloseable {

    /** The MCP endpoint path. */
    public static final String ENDPOINT = "/mcp";

    private final Tomcat tomcat;

    private final McpSyncServer server;

    private final int port;

    private HttpCatalogueServer(Tomcat tomcat, McpSyncServer server, int port) {
        this.tomcat = tomcat;
        this.server = server;
        this.port = port;
    }

    /**
     * Starts the plain catalogue server over HTTP.
     *
     * @param catalogue the catalogue
     * @return the running server
     */
    public static HttpCatalogueServer start(BookCatalogue catalogue) {
        return start(transportBuilder().build(), spec -> CatalogueServer.build(spec, catalogue));
    }

    /**
     * The servlet transport builder every lesson starts from.
     *
     * <p>Gotcha (SDK 2.2.1): the idle-session sweeper runs on {@code Schedulers.newSingle(...)}, a
     * <b>non-daemon</b> thread, and {@code closeGracefully()} disposes the subscription but not that
     * scheduler. A JVM that ever built the default provider therefore never exits by itself. The
     * lessons switch the sweeper off ({@code null}); sessions then end on {@code DELETE} or when the
     * server closes. A long-running server should keep the sweeper (clients that vanish without a
     * {@code DELETE} would otherwise leak sessions) and stop through its container's lifecycle.
     *
     * <p>The SDK checks no headers by default ({@code ServerHttpHeaderValidator.NOOP}), while the
     * specification says a server MUST validate {@code Origin}. The validator below answers 403 to a
     * web page from another site and 421 to a foreign {@code Host} (DNS rebinding).
     *
     * @return a builder with the JSON mapper, the endpoint, Origin and Host checks and no sweeper
     */
    public static HttpServletStreamableServerTransportProvider.Builder transportBuilder() {
        return HttpServletStreamableServerTransportProvider.builder()
                .jsonMapper(Json.mapper())
                .mcpEndpoint(ENDPOINT)
                .httpHeaderValidator(DefaultServerTransportSecurityValidator.builder()
                        .allowedOrigins(List.of("http://localhost:*", "http://127.0.0.1:*"))
                        .allowedHosts(List.of("localhost:*", "127.0.0.1:*"))
                        .build())
                .sessionSweepInterval(null);
    }

    /**
     * Starts any MCP server definition on a given servlet transport (lesson 05 passes a provider with
     * authentication and a server with scope filters).
     *
     * @param transport     the configured servlet transport
     * @param serverFactory builds the MCP server from {@code McpServer.sync(transport)}
     * @return the running server
     */
    public static HttpCatalogueServer start(HttpServletStreamableServerTransportProvider transport,
            Function<McpServer.SyncSpecification<?>, McpSyncServer> serverFactory) {
        Quiet.tomcat();
        // immediateExecution: run handlers on the servlet thread that is already blocked waiting for
        // them. By default the sync server hops to Reactor's boundedElastic pool, and then the response
        // is written and the async context completed from that pool. With SDK 2.2.1 on Tomcat 11 that
        // race occasionally (about 1 in 150 calls whose handler throws) ends the chunked response
        // without its last chunk, and the client sees "IOException: chunked transfer encoding".
        McpSyncServer server = serverFactory.apply(McpServer.sync(transport).immediateExecution(true));
        Tomcat tomcat = new Tomcat();
        try {
            tomcat.setBaseDir(Files.createTempDirectory("mcp-tomcat").toString());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Connector connector = new Connector();
        connector.setPort(0); // a free port, chosen by the OS: tests never collide
        // Local servers bind to loopback only; 0.0.0.0 would expose the catalogue to the network.
        connector.setProperty("address", "127.0.0.1");
        tomcat.setConnector(connector);

        Context context = tomcat.addContext("", null);
        Wrapper servlet = Tomcat.addServlet(context, "mcp", transport);
        servlet.setAsyncSupported(true); // SSE responses use servlet async I/O
        servlet.addMapping(ENDPOINT);
        try {
            tomcat.start();
        } catch (LifecycleException e) {
            throw new IllegalStateException("Tomcat did not start", e);
        }
        return new HttpCatalogueServer(tomcat, server, connector.getLocalPort());
    }

    /**
     * The port the OS assigned.
     *
     * @return the local port
     */
    public int port() {
        return port;
    }

    /**
     * Base URL for clients, without the endpoint path.
     *
     * @return for example {@code http://127.0.0.1:54321}
     */
    public String baseUrl() {
        return "http://127.0.0.1:" + port;
    }

    @Override
    public void close() {
        server.closeGracefully();
        try {
            tomcat.stop();
            tomcat.destroy();
        } catch (LifecycleException e) {
            throw new IllegalStateException(e);
        }
    }
}
