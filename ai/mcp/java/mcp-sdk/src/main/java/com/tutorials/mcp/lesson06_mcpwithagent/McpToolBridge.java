package com.tutorials.mcp.lesson06_mcpwithagent;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.tutorials.mcp.lesson02_client.CatalogueClient;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;

/**
 * Lesson 06: turns the MCP tools of one client into model tool definitions, and executes the model's
 * tool calls over MCP. This is what Spring AI's {@code SyncMcpToolCallbackProvider} and LangChain4j's
 * {@code McpToolProvider} do for you.
 *
 * <p>Failure handling is the important part: every failure becomes a <b>tool result the model can
 * read</b> (prefixed {@code ERROR:}), never an exception that kills the agent. A model can recover
 * from "No book with id B999"; it cannot recover from a stack trace.
 *
 * @author Animesh Kumar Dubey
 */
public final class McpToolBridge {

    private final McpSyncClient client;

    private final Map<String, Tool> tools;

    /**
     * Discovers the client's tools (all pages).
     *
     * @param client an initialised MCP client
     */
    public McpToolBridge(McpSyncClient client) {
        this.client = client;
        this.tools = CatalogueClient.allTools(client).stream()
                .collect(Collectors.toMap(Tool::name, Function.identity(), (a, b) -> a, java.util.LinkedHashMap::new));
    }

    /**
     * Tool definitions for the model. The MCP input schema is already JSON Schema, so it maps 1:1 to
     * a function definition. Annotations are hints from the server: trust them only for servers you
     * trust.
     *
     * @return one spec per MCP tool
     */
    public List<AgentModel.ToolSpec> specs() {
        return tools.values().stream().map(t -> new AgentModel.ToolSpec(t.name(), t.description(), t.inputSchema(),
                t.annotations() != null && Boolean.TRUE.equals(t.annotations().readOnlyHint()))).toList();
    }

    /**
     * Executes one tool call over MCP.
     *
     * @param call the model's call
     * @return text for the tool-result message
     */
    public String execute(AgentModel.ToolCall call) {
        if (!tools.containsKey(call.name())) {
            // Models hallucinate tool names; answer locally instead of sending junk to the server.
            return "ERROR: there is no tool named " + call.name() + ". Available: " + tools.keySet();
        }
        try {
            CallToolResult result = client.callTool(CallToolRequest.builder(call.name())
                    .arguments(call.arguments() == null ? Map.of() : call.arguments()).build());
            String text = CatalogueClient.text(result);
            return Boolean.TRUE.equals(result.isError()) ? "ERROR: " + text : text;
        } catch (McpError e) {
            return "ERROR: the tool call failed (" + e.getMessage() + ")";
        } catch (RuntimeException e) {
            // A timeout or a broken connection is not an McpError in SDK 2.2.1. The server may have done
            // the work already, so the model must not simply repeat a write.
            Throwable cause = e.getCause() == null ? e : e.getCause();
            return "ERROR: the tool call failed (no answer: " + cause.getClass().getSimpleName()
                    + "). It may still have run: check before you call it again.";
        }
    }
}
