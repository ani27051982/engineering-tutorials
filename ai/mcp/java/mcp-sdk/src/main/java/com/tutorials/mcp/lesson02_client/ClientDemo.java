package com.tutorials.mcp.lesson02_client;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.tutorials.mcp.catalogue.BookCatalogue;
import com.tutorials.mcp.lesson01_firstserver.CatalogueServer;
import com.tutorials.mcp.support.InMemoryTransport;
import com.tutorials.mcp.support.Quiet;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.GetPromptRequest;
import io.modelcontextprotocol.spec.McpSchema.PromptMessage;
import io.modelcontextprotocol.spec.McpSchema.TextContent;

/**
 * Lesson 02 entry point: the MCP client lifecycle against the catalogue server.
 *
 * <p>Connect and {@code initialize}, discover (tools, resource templates, prompts), use each
 * primitive, and see the three ways a call can go wrong.
 *
 * @author Animesh Kumar Dubey
 */
public final class ClientDemo {

    private ClientDemo() {
    }

    /**
     * Builds an initialised client connected in-process to a fresh catalogue server.
     *
     * @param transport the in-memory pair to use
     * @param catalogue the catalogue behind the server
     * @return the server and the client; close the client first
     */
    public static Connected connect(InMemoryTransport transport, BookCatalogue catalogue) {
        McpSyncServer server = CatalogueServer.build(McpServer.sync(transport.serverProvider()), catalogue);
        McpSyncClient client = McpClient.sync(transport.clientTransport())
                .clientInfo(McpSchema.Implementation.builder("catalogue-demo-client", "1.0.0").build())
                // Every request has a deadline; the default (20 s) is too generous for an interactive host.
                .requestTimeout(Duration.ofSeconds(5))
                .initializationTimeout(Duration.ofSeconds(5))
                .build();
        client.initialize(); // the handshake: nothing else is allowed before it
        return new Connected(server, client);
    }

    /**
     * A connected server/client pair.
     *
     * @param server the server
     * @param client the initialised client
     */
    public record Connected(McpSyncServer server, McpSyncClient client) implements AutoCloseable {

        @Override
        public void close() {
            client.closeGracefully();
            server.closeGracefully();
        }
    }

    /**
     * Runs the walkthrough and returns what it printed, for the regression test.
     *
     * @return output lines
     */
    public static List<String> walkthrough() {
        List<String> out = new ArrayList<>();
        try (Connected c = connect(new InMemoryTransport(), new BookCatalogue())) {
            McpSyncClient client = c.client();
            CatalogueClient catalogue = new CatalogueClient(client);

            out.add("server: " + client.getServerInfo().name() + " " + client.getServerInfo().version()
                    + ", protocol " + client.getCurrentInitializationResult().protocolVersion());
            out.add("instructions: " + client.getServerInstructions());

            out.add("-- discovery");
            CatalogueClient.allTools(client).forEach(t -> out.add("tool " + t.name() + " required="
                    + t.inputSchema().get("required") + " readOnly=" + t.annotations().readOnlyHint()));
            client.listResources().resources().forEach(r -> out.add("resource " + r.uri()));
            client.listResourceTemplates().resourceTemplates()
                    .forEach(t -> out.add("template " + t.uriTemplate() + " (" + t.mimeType() + ")"));
            client.listPrompts().prompts().forEach(p -> out.add("prompt " + p.name() + " args="
                    + p.arguments().stream().map(a -> a.name() + (Boolean.TRUE.equals(a.required()) ? "*" : ""))
                            .toList()));

            out.add("-- typed calls");
            catalogue.searchBooks("le guin", 5).forEach(b -> out.add("found " + b));
            out.add("book B004 = " + catalogue.book("B004"));
            out.add(catalogue.reserve("B001", "M-1"));
            var prompt = client.getPrompt(GetPromptRequest.builder("summarise_book").arguments(Map.of("book_id", "B003")).build());
            PromptMessage first = prompt.messages().get(0);
            out.add("prompt -> " + first.role() + ": " + ((TextContent) first.content()).text());

            out.add("-- failure 1: tool error (isError=true, a normal result the model can read)");
            try {
                catalogue.reserve("B001", "M-2");
            } catch (CatalogueClient.ToolFailedException e) {
                out.add("tool error: " + e.getMessage());
            }

            out.add("-- failure 2: input rejected by the server's JSON Schema validation, before the handler");
            CallToolResult invalid = client.callTool(CallToolRequest.builder("reserve_book")
                    .arguments(Map.of("book_id", "1; DROP TABLE books", "member_id", "M-1")).build());
            out.add("isError=" + invalid.isError() + ": " + CatalogueClient.text(invalid));

            out.add("-- failure 3: protocol error (McpError), e.g. an unknown tool");
            try {
                client.callTool(CallToolRequest.builder("delete_everything").arguments(Map.of()).build());
            } catch (McpError e) {
                out.add("McpError " + e.getJsonRpcError().code() + ": " + e.getMessage());
            }
        }
        return out;
    }

    /**
     * Prints the walkthrough.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        Quiet.logging();
        System.out.println("Lesson 02: an MCP client, start to finish (in-process transport)");
        walkthrough().forEach(System.out::println);
    }
}
