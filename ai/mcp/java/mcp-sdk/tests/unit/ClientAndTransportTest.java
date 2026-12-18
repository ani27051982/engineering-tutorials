package unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.tutorials.mcp.catalogue.Book;
import com.tutorials.mcp.catalogue.BookCatalogue;
import com.tutorials.mcp.lesson02_client.CatalogueClient;

import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import support.Fixtures;

/**
 * Lesson 02: the client lifecycle and the three kinds of failure, over the in-memory transport.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ClientAndTransportTest {

    @Test
    void theHandshakeComesFirstOnTheWire() {
        try (Fixtures.Pair p = Fixtures.catalogue(new BookCatalogue())) {
            var wire = p.transport().wireLog();
            assertThat(wire.get(0)).startsWith("c->s ").contains("\"method\":\"initialize\"");
            assertThat(wire.get(1)).startsWith("s->c ").contains("\"protocolVersion\"");
            assertThat(wire.get(2)).contains("notifications/initialized");
        }
    }

    @Test
    void typedFacadeDecodesStructuredContentAndResources() {
        try (Fixtures.Pair p = Fixtures.catalogue(new BookCatalogue())) {
            CatalogueClient client = new CatalogueClient(p.client());
            assertThat(client.searchBooks("herbert", 5))
                    .containsExactly(new Book("B001", "Dune", "Frank Herbert", 1965, true));
            assertThat(client.book("B003").title()).isEqualTo("The Hobbit");
            assertThat(CatalogueClient.allTools(p.client())).extracting(t -> t.name())
                    .containsExactly("search_books", "reserve_book");
        }
    }

    @Test
    void toolErrorsAreResultsNotExceptions() {
        try (Fixtures.Pair p = Fixtures.catalogue(new BookCatalogue())) {
            CallToolResult result = p.client().callTool(CallToolRequest.builder("reserve_book")
                    .arguments(Map.of("book_id", "B002", "member_id", "M-1")).build());
            assertThat(result.isError()).isTrue();
            assertThat(CatalogueClient.text(result)).isEqualTo("Foundation is not available right now");
            assertThatThrownBy(() -> new CatalogueClient(p.client()).reserve("B002", "M-1"))
                    .isInstanceOf(CatalogueClient.ToolFailedException.class);
        }
    }

    @Test
    void schemaValidationRejectsBadArgumentsBeforeTheHandler() {
        BookCatalogue catalogue = new BookCatalogue();
        try (Fixtures.Pair p = Fixtures.catalogue(catalogue)) {
            CallToolResult typo = p.client().callTool(CallToolRequest.builder("search_books")
                    .arguments(Map.of("qeury", "dune")).build());
            assertThat(typo.isError()).isTrue();
            assertThat(CatalogueClient.text(typo)).contains("input validation failed");
            CallToolResult tooMany = p.client().callTool(CallToolRequest.builder("search_books")
                    .arguments(Map.of("query", "dune", "limit", 500)).build());
            assertThat(tooMany.isError()).isTrue();
            assertThat(catalogue.find("B001")).get().extracting(Book::available).isEqualTo(true);
        }
    }

    @Test
    void protocolErrorsAreThrownAsMcpError() {
        try (Fixtures.Pair p = Fixtures.catalogue(new BookCatalogue())) {
            assertThatThrownBy(() -> p.client().callTool(CallToolRequest.builder("nope").arguments(Map.of()).build()))
                    .isInstanceOf(McpError.class)
                    .satisfies(e -> assertThat(((McpError) e).getJsonRpcError().code()).isEqualTo(-32602));
            assertThatThrownBy(() -> new CatalogueClient(p.client()).book("../../etc/passwd"))
                    .isInstanceOf(McpError.class);
        }
    }
}
