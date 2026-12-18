package unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.annotation.provider.prompt.SyncMcpPromptProvider;
import org.springframework.ai.mcp.annotation.provider.resource.SyncMcpResourceProvider;
import org.springframework.ai.mcp.annotation.provider.tool.SyncMcpToolProvider;

import com.tutorials.springmcp.catalogue.BookCatalogue;
import com.tutorials.springmcp.server.CatalogueMcpTools;

import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;

/**
 * The annotated bean on its own, and through the same providers Spring AI's auto-configuration uses
 * to turn annotations into SDK specifications. No Spring context, no transport.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CatalogueMcpToolsTest {

    private final BookCatalogue catalogue = new BookCatalogue();
    private final CatalogueMcpTools tools = new CatalogueMcpTools(catalogue);

    private static String text(CallToolResult result) {
        return ((TextContent) result.content().get(0)).text();
    }

    @Test
    void searchReturnsTextAndStructuredContent() {
        CallToolResult result = tools.searchBooks("gibson", null);
        assertThat(result.isError()).isFalse();
        assertThat(text(result)).isEqualTo("B004 | Neuromancer | William Gibson | 1984 | available");
        assertThat(result.structuredContent()).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsKey("books");
        assertThat(tools.searchBooks("  ", 5).isError()).isTrue();
        assertThat(tools.searchBooks("dune", 50).isError()).isTrue();
    }

    @Test
    void reserveValidatesIdsAndReportsBusinessErrors() {
        assertThat(text(tools.reserveBook("B001", "M-1"))).startsWith("Reserved Dune for member M-1");
        CallToolResult again = tools.reserveBook("B001", "M-2");
        assertThat(again.isError()).isTrue();
        assertThat(text(again)).isEqualTo("Dune is not available right now");
        assertThat(text(tools.reserveBook("../B001", "M-2"))).isEqualTo("book_id must look like B001");
        assertThat(text(tools.reserveBook("B003", "M-"))).isEqualTo("member_id must look like M-1");
    }

    @Test
    void resourceAndPrompt() {
        assertThat(tools.book("B003")).isEqualTo(
                "{\"id\":\"B003\",\"title\":\"The Hobbit\",\"author\":\"J. R. R. Tolkien\",\"year\":1937,\"available\":true}");
        assertThatThrownBy(() -> tools.book("B999")).isInstanceOf(McpError.class);
        var prompt = tools.summariseBook("B006", "children");
        assertThat(prompt.description()).isEqualTo("Summary of Hyperion for children");
    }

    @Test
    void annotationsBecomeSdkSpecificationsWithSchemasFromParameterNames() {
        List<SyncToolSpecification> specs = new SyncMcpToolProvider(List.of(tools)).getToolSpecifications();
        assertThat(specs).extracting(s -> s.tool().name()).containsExactlyInAnyOrder("search_books", "reserve_book");
        SyncToolSpecification reserve = specs.stream().filter(s -> s.tool().name().equals("reserve_book"))
                .findFirst().orElseThrow();
        assertThat(reserve.tool().inputSchema().get("properties"))
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP).containsOnlyKeys("book_id", "member_id");
        assertThat(reserve.tool().annotations().readOnlyHint()).isFalse();
        assertThat(new SyncMcpResourceProvider(List.of(tools)).getResourceTemplateSpecifications())
                .extracting(s -> s.resourceTemplate().uriTemplate()).containsExactly("catalogue://books/{id}");
        assertThat(new SyncMcpPromptProvider(List.of(tools)).getPromptSpecifications())
                .extracting(s -> s.prompt().name()).containsExactly("summarise_book");
    }

    @Test
    void theGeneratedHandlerMapsJsonArgumentsOntoTheMethod() {
        SyncToolSpecification search = new SyncMcpToolProvider(List.of(tools)).getToolSpecifications().stream()
                .filter(s -> s.tool().name().equals("search_books")).findFirst().orElseThrow();
        // JSON numbers arrive as Integer/Long/Double: the callback converts them to the parameter type.
        CallToolResult result = search.callHandler().apply(null, CallToolRequest.builder("search_books")
                .arguments(Map.of("query", "the", "limit", 1)).build());
        assertThat(text(result)).isEqualTo("B003 | The Hobbit | J. R. R. Tolkien | 1937 | available");
    }
}
