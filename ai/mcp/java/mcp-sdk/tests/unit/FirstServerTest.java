package unit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.tutorials.mcp.catalogue.BookCatalogue;
import com.tutorials.mcp.lesson01_firstserver.CatalogueServer;
import com.tutorials.mcp.lesson01_firstserver.RawJsonRpcSession;
import com.tutorials.mcp.support.Json;

import io.modelcontextprotocol.spec.McpSchema.Tool;
import support.Fixtures;

/**
 * Lesson 01: the server's definitions and the raw JSON-RPC conversation.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class FirstServerTest {

    @SuppressWarnings("unchecked")
    private static Map<String, Object> rpc(RawJsonRpcSession s, String line) {
        return (Map<String, Object>) Json.parse(s.request(line));
    }

    @Test
    @SuppressWarnings("unchecked")
    void handshakeNegotiatesTheLatestProtocolAndAdvertisesCapabilities() {
        try (RawJsonRpcSession s = new RawJsonRpcSession(new BookCatalogue())) {
            Map<String, Object> init = rpc(s, """
                    {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25",\
                    "capabilities":{},"clientInfo":{"name":"t","version":"1"}}}""");
            @SuppressWarnings("unchecked")
            Map<String, Object> result = (Map<String, Object>) init.get("result");
            assertThat(result.get("protocolVersion")).isEqualTo("2025-11-25");
            assertThat((Map<String, Object>) result.get("capabilities")).containsKeys("tools", "resources", "prompts",
                    "logging");
            assertThat(result.get("instructions")).isEqualTo(CatalogueServer.INSTRUCTIONS);
        }
    }

    @Test
    void anOlderClientVersionIsAcceptedAndEchoed() {
        try (RawJsonRpcSession s = new RawJsonRpcSession(new BookCatalogue())) {
            Map<String, Object> init = rpc(s, """
                    {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26",\
                    "capabilities":{},"clientInfo":{"name":"t","version":"1"}}}""");
            assertThat(((Map<?, ?>) init.get("result")).get("protocolVersion")).isEqualTo("2025-03-26");
        }
    }

    @Test
    void errorsUseJsonRpcCodes() {
        try (RawJsonRpcSession s = new RawJsonRpcSession(new BookCatalogue())) {
            rpc(s, """
                    {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25",\
                    "capabilities":{},"clientInfo":{"name":"t","version":"1"}}}""");
            s.notify("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
            Map<String, Object> missing = rpc(s,
                    "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"resources/read\",\"params\":{\"uri\":\"catalogue://books/B999\"}}");
            assertThat(((Map<?, ?>) missing.get("error")).get("code")).isEqualTo(-32002);
            Map<String, Object> unknownMethod = rpc(s, "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"books/burn\"}");
            assertThat(((Map<?, ?>) unknownMethod.get("error")).get("code")).isEqualTo(-32601);
        }
    }

    @Test
    void toolsHaveStrictSchemasAndHonestAnnotations() {
        Tool search = CatalogueServer.searchBooks(new BookCatalogue()).tool();
        assertThat(search.inputSchema()).containsEntry("additionalProperties", false)
                .containsEntry("required", List.of("query"));
        assertThat(search.outputSchema()).containsKey("properties");
        assertThat(search.annotations().readOnlyHint()).isTrue();
        Tool reserve = CatalogueServer.reserveBook(new BookCatalogue()).tool();
        assertThat(reserve.annotations().readOnlyHint()).isFalse();
        assertThat(reserve.annotations().idempotentHint()).isFalse();
    }

    @Test
    void searchReturnsStructuredAndTextContent() {
        var result = CatalogueServer.searchResult(new BookCatalogue().search("asimov", 5));
        assertThat(result.isError()).isFalse();
        assertThat(Json.pretty(result.structuredContent())).contains("\"id\" : \"B002\"");
        assertThat(result.content()).hasSize(1);
    }

    @Test
    void promptEmbedsTheBookResource() {
        try (Fixtures.Pair p = Fixtures.catalogue(new BookCatalogue())) {
            var prompt = p.client().getPrompt(io.modelcontextprotocol.spec.McpSchema.GetPromptRequest.builder("summarise_book")
                    .arguments(Map.of("book_id", "B006", "audience", "children")).build());
            assertThat(prompt.messages()).hasSize(2);
            assertThat(prompt.messages().get(1).content())
                    .isInstanceOf(io.modelcontextprotocol.spec.McpSchema.EmbeddedResource.class);
            assertThat(prompt.description()).isEqualTo("Summary of Hyperion for children");
        }
    }
}
