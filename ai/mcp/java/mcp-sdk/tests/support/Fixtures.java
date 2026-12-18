package support;

import java.time.Duration;

import com.tutorials.mcp.catalogue.BookCatalogue;
import com.tutorials.mcp.lesson01_firstserver.CatalogueServer;
import com.tutorials.mcp.support.InMemoryTransport;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;

/**
 * Shared set-up for tests: an in-process server/client pair.
 *
 * @author Animesh Kumar Dubey
 */
public final class Fixtures {

    static {
        com.tutorials.mcp.support.Quiet.logging();
    }

    private Fixtures() {
    }

    /**
     * A server and an initialised client, connected in memory.
     *
     * @param transport the pair (exposes the wire log)
     * @param server    the server
     * @param client    the client
     */
    public record Pair(InMemoryTransport transport, McpSyncServer server, McpSyncClient client)
            implements AutoCloseable {

        @Override
        public void close() {
            client.closeGracefully();
            server.closeGracefully();
        }
    }

    /**
     * Silences the SLF4J no-provider notice and Tomcat's start/stop chatter.
     */
    public static void quiet() {
        com.tutorials.mcp.support.Quiet.logging();
        com.tutorials.mcp.support.Quiet.tomcat();
    }

    /**
     * Connects a default client to any server definition.
     *
     * @param serverFactory builds the server from {@code McpServer.sync(...)}
     * @return the pair
     */
    public static Pair connect(java.util.function.Function<McpServer.SyncSpecification<?>, McpSyncServer> serverFactory) {
        InMemoryTransport transport = new InMemoryTransport();
        McpSyncServer server = serverFactory.apply(McpServer.sync(transport.serverProvider()));
        McpSyncClient client = McpClient.sync(transport.clientTransport()).requestTimeout(Duration.ofSeconds(5)).build();
        client.initialize();
        return new Pair(transport, server, client);
    }

    /**
     * The lesson 01 catalogue server, in memory.
     *
     * @param catalogue the catalogue
     * @return the pair
     */
    public static Pair catalogue(BookCatalogue catalogue) {
        return connect(spec -> CatalogueServer.build(spec, catalogue));
    }
}
