package regression;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.tutorials.mcp.catalogue.BookCatalogue;
import com.tutorials.mcp.lesson01_firstserver.CatalogueServer;
import com.tutorials.mcp.lesson03_transports.HttpCatalogueServer;
import com.tutorials.mcp.lesson03_transports.HttpTransportDemo;
import com.tutorials.mcp.lesson05_security.ScopedTools;
import com.tutorials.mcp.lesson05_security.SecureCatalogueServer;

import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.ReadResourceRequest;
import support.Fixtures;

/**
 * One test per pitfall found while writing these lessons. Each would come back silently if the
 * code (or an SDK upgrade) regressed.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class KnownPitfallsTest {

    @Test
    void templateOnlyServerMustDeclareResourcesExplicitly() {
        // SDK default capabilities look only at static resources: with templates alone, "resources"
        // is missing and clients never ask for the templates.
        try (Fixtures.Pair p = Fixtures.connect(spec -> spec
                .resourceTemplates(CatalogueServer.bookResource(new BookCatalogue())).build())) {
            assertThat(p.client().getServerCapabilities().resources()).isNull();
        }
        try (Fixtures.Pair p = Fixtures.connect(spec -> spec.capabilities(CatalogueServer.capabilities())
                .resourceTemplates(CatalogueServer.bookResource(new BookCatalogue())).build())) {
            assertThat(p.client().getServerCapabilities().resources()).isNotNull();
            assertThat(p.client().listResourceTemplates().resourceTemplates()).hasSize(1);
        }
    }

    @Test
    void httpServerLeavesNoNonDaemonThreadsBehind() {
        // SDK 2.2.1's session sweeper is a non-daemon scheduler that closeGracefully never disposes.
        // HttpCatalogueServer turns it off; without that, a demo JVM never exits.
        try (HttpCatalogueServer server = HttpCatalogueServer.start(new BookCatalogue())) {
            HttpTransportDemo.connect(server.baseUrl()).closeGracefully();
        }
        assertThat(Thread.getAllStackTraces().keySet()).noneMatch(t -> t.isAlive() && !t.isDaemon()
                && t.getName().contains("session-sweeper"));
    }

    @Test
    void handlerErrorsOverHttpAlwaysArriveAsJsonRpcErrors() {
        // Before HttpCatalogueServer set immediateExecution(true), roughly 1 in 150 of these calls
        // failed with "IOException: chunked transfer encoding" instead of the McpError below.
        try (HttpCatalogueServer server = HttpCatalogueServer.start(new BookCatalogue())) {
            var client = HttpTransportDemo.connect(server.baseUrl());
            try {
                int mcpErrors = 0;
                for (int i = 0; i < 300; i++) {
                    try {
                        client.readResource(ReadResourceRequest.builder("catalogue://books/B999").build());
                    } catch (McpError expected) {
                        mcpErrors++;
                    }
                }
                assertThat(mcpErrors).isEqualTo(300);
            } finally {
                client.closeGracefully();
            }
        }
    }

    @Test
    void aListFilterAloneDoesNotStopAHiddenToolFromRunning() {
        // The filter hides reserve_book from tools/list, but the unguarded handler still runs when
        // called by name. That is why SecureCatalogueServer wraps handlers with ScopedTools.require.
        BookCatalogue catalogue = new BookCatalogue();
        try (Fixtures.Pair p = Fixtures.connect(spec -> spec
                .tools(CatalogueServer.searchBooks(catalogue), CatalogueServer.reserveBook(catalogue))
                .addToolFilter(ScopedTools.visibleFor(SecureCatalogueServer.SCOPES)).build())) {
            assertThat(p.client().listTools().tools()).isEmpty();
            var result = p.client().callTool(CallToolRequest.builder("reserve_book")
                    .arguments(Map.of("book_id", "B001", "member_id", "M-1")).build());
            assertThat(result.isError()).isFalse();
            assertThat(catalogue.find("B001")).get().extracting(b -> b.available()).isEqualTo(false);
        }
    }

    @Test
    void unknownArgumentsAreRejectedNotIgnored() {
        try (Fixtures.Pair p = Fixtures.catalogue(new BookCatalogue())) {
            var result = p.client().callTool(CallToolRequest.builder("search_books")
                    .arguments(Map.of("query", "dune", "qeury", "x")).build());
            assertThat(result.isError()).isTrue();
        }
    }
}
