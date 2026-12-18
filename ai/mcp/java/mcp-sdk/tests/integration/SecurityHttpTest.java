package integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.tutorials.mcp.catalogue.BookCatalogue;
import com.tutorials.mcp.lesson02_client.CatalogueClient;
import com.tutorials.mcp.lesson03_transports.HttpCatalogueServer;
import com.tutorials.mcp.lesson05_security.SecureCatalogueServer;
import com.tutorials.mcp.lesson05_security.SecurityDemo;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import support.Fixtures;

/**
 * Lesson 05 over real HTTP: authentication at the transport, authorisation per tool, input guards.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class SecurityHttpTest {

    private final BookCatalogue catalogue = new BookCatalogue();
    private HttpCatalogueServer server;

    @BeforeEach
    void start() {
        Fixtures.quiet();
        server = SecureCatalogueServer.start(SecureCatalogueServer.demoTokens(), catalogue);
    }

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    void authenticationHappensBeforeAnyMcpMessageIsRead() {
        String url = server.baseUrl();
        assertThat(SecurityDemo.rawInitializeStatus(url)).isEqualTo(401);
        assertThat(SecurityDemo.rawInitializeStatus(url, "Authorization", "Bearer guess")).isEqualTo(401);
        assertThat(SecurityDemo.rawInitializeStatus(url, "Authorization", SecureCatalogueServer.READER_TOKEN))
                .isEqualTo(401);
        assertThat(SecurityDemo.rawInitializeStatus(url, "Authorization", "Bearer "
                + SecureCatalogueServer.READER_TOKEN, "Origin", "https://evil.example")).isEqualTo(403);
        assertThat(SecurityDemo.rawInitializeStatus(url, "Authorization", "Bearer "
                + SecureCatalogueServer.READER_TOKEN)).isEqualTo(200);
    }

    @Test
    void scopesDecideWhatEachClientSeesAndMayCall() {
        McpSyncClient reader = SecurityDemo.connect(server.baseUrl(), SecureCatalogueServer.READER_TOKEN);
        McpSyncClient librarian = SecurityDemo.connect(server.baseUrl(), SecureCatalogueServer.LIBRARIAN_TOKEN);
        try {
            assertThat(CatalogueClient.allTools(reader)).extracting(t -> t.name()).containsExactly("search_books");
            assertThat(CatalogueClient.allTools(librarian)).extracting(t -> t.name())
                    .containsExactly("search_books", "reserve_book");
            assertThatThrownBy(() -> reader.callTool(CallToolRequest.builder("reserve_book")
                    .arguments(Map.of("book_id", "B001", "member_id", "M-1")).build()))
                    .isInstanceOf(McpError.class);
            assertThat(catalogue.find("B001")).get().extracting(b -> b.available()).isEqualTo(true);
            assertThat(new CatalogueClient(librarian).reserve("B001", "M-1")).startsWith("Reserved Dune");
            assertThat(new CatalogueClient(reader).book("B003").title()).isEqualTo("The Hobbit");
        } finally {
            reader.closeGracefully();
            librarian.closeGracefully();
        }
    }

    @Test
    void guardedHandlersCleanAndBoundTheirInput() {
        McpSyncClient reader = SecurityDemo.connect(server.baseUrl(), SecureCatalogueServer.READER_TOKEN);
        try {
            var cleaned = reader.callTool(CallToolRequest.builder("search_books")
                    .arguments(Map.of("query", "Hyper\u200Bion")).build());
            assertThat(CatalogueClient.text(cleaned)).contains("B006 | Hyperion");
            var tooLong = reader.callTool(CallToolRequest.builder("search_books")
                    .arguments(Map.of("query", "x".repeat(5000))).build());
            assertThat(tooLong.isError()).isTrue();
        } finally {
            reader.closeGracefully();
        }
    }
}
