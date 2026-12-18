package com.tutorials.springmcp.client;

import java.util.List;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.mcp.McpToolFilter;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;

import com.tutorials.springmcp.fake.FakeLibrarianChatModel;

import io.modelcontextprotocol.client.McpSyncClient;

/**
 * The MCP client application: no web server, one MCP connection (configured by properties), the
 * stand-in {@link FakeLibrarianChatModel} and a {@link LibraryAssistant}.
 *
 * <p>No component scanning on purpose: the server's beans live in another package and must not
 * end up in this context.
 *
 * @author Animesh Kumar Dubey
 */
@SpringBootConfiguration
@EnableAutoConfiguration
public class AssistantApplication {

    /** Name of the MCP connection in {@code spring.ai.mcp.client.streamable-http.connections.*}. */
    public static final String CONNECTION = "catalogue";

    /**
     * The stand-in model (a real app would add a provider starter instead, for example OpenAI).
     *
     * @param toolCallingManager resolves tool definitions
     * @return the model
     */
    @Bean
    FakeLibrarianChatModel chatModel(ToolCallingManager toolCallingManager) {
        return new FakeLibrarianChatModel(toolCallingManager);
    }

    /**
     * The assistant, wired to every tool of every MCP connection.
     *
     * @param builder  auto-configured ChatClient builder
     * @param mcpTools auto-configured provider of MCP tool callbacks
     * @return the assistant
     */
    @Bean
    LibraryAssistant libraryAssistant(ChatClient.Builder builder, SyncMcpToolCallbackProvider mcpTools) {
        return new LibraryAssistant(builder, mcpTools);
    }

    /**
     * Client-side policy: with {@code library.assistant.read-only=true} only tools the server marks
     * read-only reach the model. The MCP client still sees all tools; the model never does.
     * Remember that annotations are the server's claims: use this with servers you trust.
     *
     * @return the filter
     */
    @Bean
    @ConditionalOnProperty(name = "library.assistant.read-only", havingValue = "true")
    McpToolFilter readOnlyTools() {
        return (connection, tool) -> tool.annotations() != null
                && Boolean.TRUE.equals(tool.annotations().readOnlyHint());
    }

    /**
     * Starts a client context against a running MCP server.
     *
     * @param baseUrl  the server, for example {@code http://127.0.0.1:8080}
     * @param readOnly whether to apply the read-only tool filter
     * @return the context; closing it closes the MCP session
     */
    public static ConfigurableApplicationContext start(String baseUrl, boolean readOnly) {
        return new SpringApplicationBuilder(AssistantApplication.class)
                .properties(clientProperties(baseUrl, readOnly))
                .run();
    }

    /**
     * The client's configuration.
     *
     * @param baseUrl  the server base URL
     * @param readOnly whether to apply the read-only tool filter
     * @return property key=value pairs
     */
    public static String[] clientProperties(String baseUrl, boolean readOnly) {
        return new String[] {
            "spring.main.web-application-type=none",
            "spring.main.banner-mode=off",
            "logging.level.root=WARN",
            "logging.level.org.springframework.ai.mcp.annotation=ERROR",
            // SyncMcpToolCallback logs every isError result at ERROR level before handing it to the
            // model. Tool errors are expected traffic here (the model reads and recovers from them).
            "logging.level.org.springframework.ai.mcp.SyncMcpToolCallback=OFF",
            // The server starter is on the classpath too: switch it off in the client.
            "spring.ai.mcp.server.enabled=false",
            "spring.ai.mcp.client.name=library-assistant",
            "spring.ai.mcp.client.version=1.0.0",
            "spring.ai.mcp.client.request-timeout=10s",
            "spring.ai.mcp.client.streamable-http.connections." + CONNECTION + ".url=" + baseUrl,
            "spring.ai.mcp.client.streamable-http.connections." + CONNECTION + ".endpoint=/mcp",
            "library.assistant.read-only=" + readOnly,
        };
    }

    /**
     * The SDK client the starter created for {@link #CONNECTION}. The starter registers all clients
     * as one {@code List<McpSyncClient>} bean; with a single connection it is the only element.
     *
     * @param context a client context
     * @return the MCP client
     */
    @SuppressWarnings("unchecked")
    public static McpSyncClient mcpClient(ConfigurableApplicationContext context) {
        return ((List<McpSyncClient>) context.getBean("mcpSyncClients", List.class)).get(0);
    }
}
