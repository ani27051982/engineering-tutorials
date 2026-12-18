package com.tutorials.springmcp.demo;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;

import com.tutorials.springmcp.client.AssistantApplication;
import com.tutorials.springmcp.client.LibraryAssistant;
import com.tutorials.springmcp.fake.FakeLibrarianChatModel;
import com.tutorials.springmcp.server.CatalogueServerApplication;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema.GetPromptRequest;
import io.modelcontextprotocol.spec.McpSchema.ReadResourceRequest;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.TextResourceContents;

/**
 * Entry point: starts the Spring AI MCP server on a free port, then a separate client context that
 * feeds the server's tools to ChatClient, and prints a deterministic transcript.
 *
 * @author Animesh Kumar Dubey
 */
public final class SpringMcpDemo {

    /** What the user asks the assistant, in order. */
    public static final List<String> QUESTIONS = List.of(
            "Find books by Le Guin",
            "Reserve \"Neuromancer\" for M-7",
            "Reserve \"Foundation\" for M-7",
            "Reserve \"Neuromancer\" for M-8",
            "Reserve \"Dune\" for M-1234567",
            "What is the weather like?");

    private SpringMcpDemo() {
    }

    /**
     * Base URL of a running server context.
     *
     * @param server the server context
     * @return for example {@code http://127.0.0.1:54321}
     */
    public static String baseUrl(ConfigurableApplicationContext server) {
        int port = ((WebServerApplicationContext) server).getWebServer().getPort();
        return "http://127.0.0.1:" + port;
    }

    /**
     * Runs the demo.
     *
     * @return output lines (no ports, so they are deterministic)
     */
    public static List<String> run() {
        List<String> out = new ArrayList<>();
        try (ConfigurableApplicationContext server = CatalogueServerApplication.start(0);
                ConfigurableApplicationContext client = AssistantApplication.start(baseUrl(server), false)) {
            McpSyncClient mcp = AssistantApplication.mcpClient(client);
            out.add("-- the raw MCP client Spring AI created");
            out.add("server: " + mcp.getServerInfo().name() + " " + mcp.getServerInfo().version());
            out.add("resource templates: " + mcp.listResourceTemplates().resourceTemplates().stream()
                    .map(t -> t.uriTemplate()).toList());
            out.add("read catalogue://books/B003 -> " + ((TextResourceContents) mcp.readResource(
                    ReadResourceRequest.builder("catalogue://books/B003").build()).contents().get(0)).text());
            var prompt = mcp.getPrompt(GetPromptRequest.builder("summarise_book")
                    .arguments(Map.of("book_id", "B001", "audience", "children")).build());
            out.add("prompt -> " + ((TextContent) prompt.messages().get(0).content()).text());

            LibraryAssistant assistant = client.getBean(LibraryAssistant.class);
            FakeLibrarianChatModel model = client.getBean(FakeLibrarianChatModel.class);
            out.add("-- ChatClient with the MCP tools " + assistant.toolNames());
            for (String question : QUESTIONS) {
                int before = model.toolCalls().size();
                String answer = assistant.ask(question);
                out.add("user: " + question);
                model.toolCalls().subList(before, model.toolCalls().size()).forEach(c -> out.add("  tool: " + c));
                out.add("  assistant: " + answer);
            }

            out.add("-- a second client with the read-only tool filter");
            try (ConfigurableApplicationContext cautious = AssistantApplication.start(baseUrl(server), true)) {
                LibraryAssistant readOnly = cautious.getBean(LibraryAssistant.class);
                out.add("tools offered to the model: " + readOnly.toolNames());
                out.add("user: Reserve \"Dune\" for M-9");
                out.add("  assistant: " + readOnly.ask("Reserve \"Dune\" for M-9"));
            }
        }
        return out;
    }

    /**
     * Prints the demo.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        System.out.println("Spring AI MCP: annotated server + ChatClient over MCP tools (stand-in model)");
        run().forEach(System.out::println);
    }
}
