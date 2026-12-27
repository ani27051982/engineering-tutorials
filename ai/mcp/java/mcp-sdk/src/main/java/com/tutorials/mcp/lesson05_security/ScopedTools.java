package com.tutorials.mcp.lesson05_security;

import java.util.Map;
import java.util.Optional;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.schema.JsonSchemaValidator;
import io.modelcontextprotocol.server.McpServerFeatures.SyncResourceTemplateSpecification;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpSyncListFilter;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.ErrorCodes;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import io.modelcontextprotocol.util.ToolInputValidator;

/**
 * Lesson 05: per-client tool scopes, in two layers that must <b>both</b> exist.
 *
 * <ol>
 *   <li>{@link #visibleFor(Map)}: a list filter, so {@code tools/list} only shows a client the tools
 *       it may use. This keeps them out of the model's context (smaller prompt, no temptation).</li>
 *   <li>{@link #require(String, SyncToolSpecification)}: the check inside the call handler. The SDK
 *       documents that a filter hides a tool from listings <b>only</b>: "a hidden tool called by
 *       name still executes". A client that guesses or remembers the name would get through without
 *       this second layer.</li>
 * </ol>
 *
 * <p>A denied call is answered exactly like a call to a tool that does not exist, so a probing client
 * cannot even learn which tools are there.
 *
 * @author Animesh Kumar Dubey
 */
public final class ScopedTools {

    private static final JsonSchemaValidator SCHEMAS = McpJsonDefaults.getSchemaValidator();

    private ScopedTools() {
    }

    /**
     * The principal the transport put into the request context, if any.
     *
     * @param context the transport context of the current request
     * @return the principal
     */
    public static Optional<ClientPrincipal> principal(McpTransportContext context) {
        return context == null ? Optional.empty()
                : Optional.ofNullable(context.get(ClientPrincipal.CONTEXT_KEY)).map(ClientPrincipal.class::cast);
    }

    /**
     * Layer 1: hides tools the caller has no scope for.
     *
     * @param requiredScopeByTool tool name to required scope; a tool missing from the map is hidden
     *                            (deny by default)
     * @return the filter
     */
    public static McpSyncListFilter<Tool> visibleFor(Map<String, String> requiredScopeByTool) {
        return (context, tool) -> {
            String scope = requiredScopeByTool.get(tool.name());
            return scope != null && principal(context).map(p -> p.has(scope)).orElse(false);
        };
    }

    /**
     * Layer 2: wraps a tool so its handler refuses callers without the scope, then validates the
     * arguments. Build the server with {@code validateToolInputs(false)}, or its own check runs before
     * this one.
     *
     * @param scope the scope the caller needs
     * @param spec  the tool to protect
     * @return a protected copy
     */
    public static SyncToolSpecification require(String scope, SyncToolSpecification spec) {
        return new SyncToolSpecification(spec.tool(), (exchange, request) -> {
            if (!principal(exchange.transportContext()).map(p -> p.has(scope)).orElse(false)) {
                throw unknownTool(request.name());
            }
            // The arguments are checked here, after the scope. Left to the server, the check runs first
            // and its error text would show a caller without the scope that the tool exists.
            CallToolResult invalid = ToolInputValidator.validate(spec.tool(), request.arguments(), true, SCHEMAS);
            return invalid != null ? invalid : spec.callHandler().apply(exchange, request);
        });
    }

    /**
     * Wraps a resource template so reads need a scope too: resources leak data just as tools do.
     *
     * @param scope the scope the caller needs
     * @param spec  the template to protect
     * @return a protected copy
     */
    public static SyncResourceTemplateSpecification require(String scope, SyncResourceTemplateSpecification spec) {
        return new SyncResourceTemplateSpecification(spec.resourceTemplate(), (exchange, request) -> {
            if (!principal(exchange.transportContext()).map(p -> p.has(scope)).orElse(false)) {
                throw McpError.builder(ErrorCodes.RESOURCE_NOT_FOUND).message("Resource not found").build();
            }
            return spec.readHandler().apply(exchange, request);
        });
    }

    /**
     * The same error the SDK returns for a tool that does not exist.
     *
     * @param name the requested tool name
     * @return the error to throw
     */
    public static McpError unknownTool(String name) {
        return McpError.builder(ErrorCodes.INVALID_PARAMS).message("Unknown tool: invalid_tool_name")
                .data("Tool not found: " + name).build();
    }
}
