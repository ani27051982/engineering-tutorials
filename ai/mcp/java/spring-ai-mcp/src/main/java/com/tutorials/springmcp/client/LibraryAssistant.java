package com.tutorials.springmcp.client;

import java.util.Arrays;
import java.util.List;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;

/**
 * A ChatClient whose tools are the remote MCP server's tools.
 *
 * <p>The only MCP-specific line is the {@link ToolCallbackProvider}: Spring AI's MCP client starter
 * connects to every configured server at start-up, lists its tools and wraps each one in a
 * {@code SyncMcpToolCallback}. From ChatClient's point of view they are ordinary tools; the
 * auto-registered {@code ToolCallingAdvisor} runs them when the model asks.
 *
 * @author Animesh Kumar Dubey
 */
public class LibraryAssistant {

    /** The system prompt. Tool descriptions come from the server, not from here. */
    public static final String SYSTEM = "You are a library assistant. Use the catalogue tools; search before"
            + " you reserve and never invent book ids.";

    private final ChatClient chatClient;
    private final ToolCallbackProvider mcpTools;

    /**
     * Creates the assistant.
     *
     * @param builder  ChatClient builder (auto-configured around the ChatModel bean)
     * @param mcpTools the MCP tools as Spring AI tool callbacks
     */
    public LibraryAssistant(ChatClient.Builder builder, ToolCallbackProvider mcpTools) {
        this.mcpTools = mcpTools;
        // defaultTools(...) takes the provider itself (2.x; defaultToolCallbacks is deprecated for
        // removal). Its callbacks are resolved per request, so tools a server adds later show up.
        this.chatClient = builder.defaultSystem(SYSTEM).defaultTools(mcpTools).build();
    }

    /**
     * Asks one question (one ChatClient call, however many tool rounds it takes).
     *
     * @param question the user's words
     * @return the model's final answer
     */
    public String ask(String question) {
        return chatClient.prompt().user(question).call().content();
    }

    /**
     * Names of the tools the model is offered.
     *
     * @return tool names, as the model sees them
     */
    public List<String> toolNames() {
        return Arrays.stream(mcpTools.getToolCallbacks()).map(ToolCallback::getToolDefinition)
                .map(d -> d.name()).sorted().toList();
    }
}
