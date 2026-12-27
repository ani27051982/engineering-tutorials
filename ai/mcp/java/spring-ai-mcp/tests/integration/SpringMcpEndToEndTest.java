package integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.context.ConfigurableApplicationContext;

import com.tutorials.springmcp.catalogue.BookCatalogue;
import com.tutorials.springmcp.client.AssistantApplication;
import com.tutorials.springmcp.client.LibraryAssistant;
import com.tutorials.springmcp.demo.SpringMcpDemo;
import com.tutorials.springmcp.server.CatalogueServerApplication;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.ReadResourceRequest;
import io.modelcontextprotocol.spec.McpSchema.TextContent;

/**
 * The Spring AI MCP server on a real port (127.0.0.1, chosen by the OS) and a separate Spring AI
 * client context talking to it over Streamable HTTP. One server for the class: Boot start-up costs.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SpringMcpEndToEndTest {

    private ConfigurableApplicationContext server;
    private ConfigurableApplicationContext client;

    @BeforeAll
    void start() {
        server = CatalogueServerApplication.start(0);
        client = AssistantApplication.start(SpringMcpDemo.baseUrl(server), false);
    }

    @AfterAll
    void stop() {
        client.close();
        server.close();
    }

    @Test
    void theStarterConnectsAndInitialisesAtStartUp() {
        McpSyncClient mcp = AssistantApplication.mcpClient(client);
        assertThat(mcp.isInitialized()).isTrue();
        assertThat(mcp.getServerInfo().name()).isEqualTo("library-catalogue");
        assertThat(mcp.getServerInstructions()).contains("Search before you reserve");
        assertThat(client.getBean(LibraryAssistant.class).toolNames()).containsExactly("reserve_book", "search_books");
    }

    @Test
    void chatClientRunsMcpToolsThroughTheToolCallingAdvisor() {
        LibraryAssistant assistant = client.getBean(LibraryAssistant.class);
        assertThat(assistant.ask("Find books by Simmons"))
                .isEqualTo("Here is what the catalogue says: B006 | Hyperion | Dan Simmons | 1989 | available");
        assertThat(assistant.ask("Reserve \"The Hobbit\" for M-31")).startsWith("Done. Reserved The Hobbit");
        BookCatalogue serverSide = server.getBean(BookCatalogue.class);
        assertThat(serverSide.find("B003")).get().extracting(b -> b.available()).isEqualTo(false);
    }

    @Test
    void protocolErrorsAndSchemaValidationReachTheRawClient() {
        McpSyncClient mcp = AssistantApplication.mcpClient(client);
        assertThatThrownBy(() -> mcp.readResource(ReadResourceRequest.builder("catalogue://books/B999").build()))
                .isInstanceOf(McpError.class);
        var missingArgument = mcp.callTool(CallToolRequest.builder("reserve_book")
                .arguments(Map.of("book_id", "B001")).build());
        assertThat(missingArgument.isError()).isTrue();
        assertThat(((TextContent) missingArgument.content().get(0)).text()).contains("member_id");
    }

    @Test
    void theReadOnlyFilterHidesWritesFromTheModel() {
        try (ConfigurableApplicationContext cautious = AssistantApplication.start(SpringMcpDemo.baseUrl(server), true)) {
            LibraryAssistant readOnly = cautious.getBean(LibraryAssistant.class);
            assertThat(readOnly.toolNames()).containsExactly("search_books");
            assertThat(readOnly.ask("Reserve \"Dune\" for M-2")).isEqualTo("I do not have a tool for that.");
            // The MCP client itself still sees everything: the filter is about the model.
            assertThat(AssistantApplication.mcpClient(cautious).listTools().tools()).hasSize(2);
        }
    }

    @Test
    void aWebPageFromAnotherSiteIsRefused() throws Exception {
        // Spring AI's transport checks no headers by default; the specification says a server MUST
        // validate Origin and answer 403 when it is foreign.
        assertThat(initialize("Origin", "https://evil.example").statusCode()).isEqualTo(403);
        assertThat(initialize("Origin", "http://localhost:3000").statusCode()).isEqualTo(200);
    }

    @Test
    void theEndpointSpeaksPlainStreamableHttp() throws Exception {
        HttpResponse<String> init = initialize();
        assertThat(init.statusCode()).isEqualTo(200);
        assertThat(init.headers().firstValue("Mcp-Session-Id")).isPresent();
        assertThat(init.body()).contains("\"name\":\"library-catalogue\"");
    }

    private HttpResponse<String> initialize(String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(SpringMcpDemo.baseUrl(server) + "/mcp"))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25",\
                        "capabilities":{},"clientInfo":{"name":"raw","version":"1"}}}"""));
        if (headers.length > 0) {
            request.headers(headers);
        }
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
