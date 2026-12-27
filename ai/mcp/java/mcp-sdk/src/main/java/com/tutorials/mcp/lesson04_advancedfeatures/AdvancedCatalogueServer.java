package com.tutorials.mcp.lesson04_advancedfeatures;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.tutorials.mcp.catalogue.Book;
import com.tutorials.mcp.catalogue.BookCatalogue;
import com.tutorials.mcp.lesson01_firstserver.CatalogueServer;

import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.CreateMessageRequest;
import io.modelcontextprotocol.spec.McpSchema.CreateMessageResult;
import io.modelcontextprotocol.spec.McpSchema.ElicitFormRequest;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import io.modelcontextprotocol.spec.McpSchema.LoggingLevel;
import io.modelcontextprotocol.spec.McpSchema.LoggingMessageNotification;
import io.modelcontextprotocol.spec.McpSchema.ModelPreferences;
import io.modelcontextprotocol.spec.McpSchema.ProgressNotification;
import io.modelcontextprotocol.spec.McpSchema.Role;
import io.modelcontextprotocol.spec.McpSchema.SamplingMessage;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.Tool;

/**
 * Lesson 04: the server-to-client features. The catalogue server gains three tools, each of which
 * calls <b>back</b> into the client while the tool runs:
 * <ul>
 *   <li>{@code write_blurb}: <b>sampling</b>. The server borrows the host's LLM
 *       ({@code sampling/createMessage}); it needs no API key or model of its own.</li>
 *   <li>{@code reserve_with_confirmation}: <b>elicitation</b>. The server asks the user, through the
 *       host's UI, to confirm and pick a pickup branch ({@code elicitation/create}, form mode).</li>
 *   <li>{@code reindex_catalogue}: <b>progress</b> ({@code notifications/progress}, only if the caller
 *       sent a progress token) and <b>logging</b> ({@code notifications/message}, filtered by the
 *       level the client set with {@code logging/setLevel}).</li>
 * </ul>
 *
 * <p>All three only work over a session-based transport (stdio, or Streamable HTTP with sessions):
 * the server must be able to send a request to the client in the middle of handling one.
 *
 * @author Animesh Kumar Dubey
 */
public final class AdvancedCatalogueServer {

    /** Pickup branches offered in the elicitation form. */
    public static final List<String> BRANCHES = List.of("Central", "Riverside", "Hilltop");

    private AdvancedCatalogueServer() {
    }

    /**
     * Builds the server: lesson 01's primitives plus the three tools of this lesson.
     *
     * @param spec      a specification for any session-based transport
     * @param catalogue the catalogue
     * @return the running server
     */
    public static McpSyncServer build(McpServer.SyncSpecification<?> spec, BookCatalogue catalogue) {
        return CatalogueServer.configure(spec, catalogue)
                .tools(writeBlurb(catalogue), reserveWithConfirmation(catalogue), reindexCatalogue(catalogue))
                .build();
    }

    private static Map<String, Object> objectSchema(Map<String, Object> properties, List<String> required) {
        return CatalogueServer.objectSchema(properties, required);
    }

    private static Map<String, Object> bookIdProperty() {
        return Map.of("type", "string", "pattern", CatalogueServer.BOOK_ID.pattern());
    }

    // ------------------------------------------------------------------------------------------
    // Sampling
    // ------------------------------------------------------------------------------------------

    /**
     * {@code write_blurb}: asks the client's model for a one-sentence blurb.
     *
     * @param catalogue the catalogue
     * @return the tool specification
     */
    @SuppressWarnings("deprecation") // sampling is deprecated from protocol 2026-07-28 (SEP-2577): see README
    public static SyncToolSpecification writeBlurb(BookCatalogue catalogue) {
        Tool tool = Tool.builder("write_blurb", objectSchema(Map.of("book_id", bookIdProperty()), List.of("book_id")))
                .description("Write a one-sentence promotional blurb for a book (uses the client's model).")
                .build();
        return SyncToolSpecification.builder().tool(tool).callHandler((exchange, request) -> {
            // Capabilities are negotiated at initialize: check before calling, or the client errors.
            if (exchange.getClientCapabilities().sampling() == null) {
                return CatalogueServer.error("write_blurb needs a client that supports sampling");
            }
            String id = String.valueOf(request.arguments().get("book_id"));
            Book book = catalogue.find(id).orElse(null);
            if (book == null) {
                return CatalogueServer.error("No book with id " + id);
            }
            CreateMessageResult reply = exchange.createMessage(CreateMessageRequest.builder(
                    List.of(SamplingMessage.builder(Role.USER, TextContent.builder(
                            "Write a one-sentence blurb for \"" + book.title() + "\" by " + book.author() + ".")
                            .build()).build()), 80)
                    .systemPrompt("You write short, spoiler-free library blurbs.")
                    // Hints, not orders: the host picks the model. Cheap and fast is enough here.
                    .modelPreferences(ModelPreferences.builder().speedPriority(0.8).costPriority(0.8)
                            .intelligencePriority(0.2).build())
                    // Do not ask the host to include other conversation context: least privilege.
                    .includeContext(CreateMessageRequest.ContextInclusionStrategy.NONE)
                    .temperature(0.0)
                    .build());
            String text = reply.content() instanceof TextContent t ? t.text() : "(non-text reply)";
            return CallToolResult.builder().addTextContent(text + " [model: " + reply.model() + "]")
                    .isError(false).build();
        }).build();
    }

    // ------------------------------------------------------------------------------------------
    // Elicitation
    // ------------------------------------------------------------------------------------------

    /**
     * The form shown to the user. Elicitation schemas are deliberately flat: primitive properties
     * only (string, number, boolean, enum), no nesting.
     *
     * @return the requested schema
     */
    public static Map<String, Object> confirmationSchema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("confirm", Map.of("type", "boolean", "title", "Reserve this book?"));
        props.put("branch", Map.of("type", "string", "title", "Pickup branch", "enum", BRANCHES));
        return Map.of("type", "object", "properties", props, "required", List.of("confirm", "branch"));
    }

    /**
     * {@code reserve_with_confirmation}: a write that asks the human first.
     *
     * @param catalogue the catalogue
     * @return the tool specification
     */
    public static SyncToolSpecification reserveWithConfirmation(BookCatalogue catalogue) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("book_id", bookIdProperty());
        props.put("member_id", Map.of("type", "string", "pattern", CatalogueServer.MEMBER_ID.pattern()));
        Tool tool = Tool.builder("reserve_with_confirmation",
                        objectSchema(props, List.of("book_id", "member_id")))
                .description("Reserve a book after the user confirms and picks a pickup branch.")
                .build();
        return SyncToolSpecification.builder().tool(tool).callHandler((exchange, request) -> {
            if (exchange.getClientCapabilities().elicitation() == null) {
                return CatalogueServer.error("reserve_with_confirmation needs a client that supports elicitation");
            }
            String memberId = String.valueOf(request.arguments().get("member_id"));
            String id = String.valueOf(request.arguments().get("book_id"));
            Book book = catalogue.find(id).orElse(null);
            if (book == null) {
                return CatalogueServer.error("No book with id " + id);
            }
            // Never use elicitation for secrets (passwords, card numbers): the spec forbids it and the
            // answer passes through the host, the model's context and this server's logs.
            ElicitResult answer = exchange.createElicitation(ElicitFormRequest.builder(
                    "Reserve \"" + book.title() + "\" for member " + memberId + "?", confirmationSchema()).build());
            return switch (answer.action()) {
                case ACCEPT -> accepted(catalogue, book, memberId, answer.content());
                case DECLINE -> CatalogueServer.error("The user declined the reservation.");
                case CANCEL -> CatalogueServer.error("The user dismissed the confirmation; nothing was reserved.");
            };
        }).build();
    }

    private static CallToolResult accepted(BookCatalogue catalogue, Book book, String memberId,
            Map<String, Object> content) {
        // The client already validated against the schema, but this server cannot trust that.
        Object branch = content == null ? null : content.get("branch");
        if (content == null || !Boolean.TRUE.equals(content.get("confirm"))) {
            return CatalogueServer.error("The user did not confirm the reservation.");
        }
        if (!(branch instanceof String b) || !BRANCHES.contains(b)) {
            throw McpError.builder(McpSchema.ErrorCodes.INVALID_PARAMS).message("Invalid pickup branch").build();
        }
        CallToolResult result = CatalogueServer.reserve(catalogue, book.id(), memberId);
        if (Boolean.TRUE.equals(result.isError())) {
            return result;
        }
        String text = ((TextContent) result.content().get(0)).text() + ", pickup at " + branch;
        return CallToolResult.builder().addTextContent(text).isError(false).build();
    }

    // ------------------------------------------------------------------------------------------
    // Progress and logging
    // ------------------------------------------------------------------------------------------

    /**
     * {@code reindex_catalogue}: a "long" job that reports progress and logs.
     *
     * @param catalogue the catalogue
     * @return the tool specification
     */
    public static SyncToolSpecification reindexCatalogue(BookCatalogue catalogue) {
        Tool tool = Tool.builder("reindex_catalogue", objectSchema(Map.of(), List.of()))
                .description("Rebuild the search index. Reports progress when the caller asks for it.")
                .build();
        return SyncToolSpecification.builder().tool(tool).callHandler((exchange, request) -> {
            List<Book> books = catalogue.all();
            // Progress is opt-in per request: no token, no notifications.
            Object token = request.progressToken();
            log(exchange, LoggingLevel.INFO, "reindex started for " + books.size() + " books");
            for (int i = 0; i < books.size(); i++) {
                Book b = books.get(i);
                log(exchange, LoggingLevel.DEBUG, "indexed " + b.id());
                if (token != null) {
                    exchange.progressNotification(ProgressNotification.builder(token, i + 1)
                            .total((double) books.size()).message("Indexed " + b.title()).build());
                }
            }
            log(exchange, LoggingLevel.WARNING, "2 books are on loan and were indexed as unavailable");
            return CallToolResult.builder().addTextContent("Indexed " + books.size() + " books").isError(false)
                    .build();
        }).build();
    }

    @SuppressWarnings("deprecation") // logging is deprecated from protocol 2026-07-28 (SEP-2577): see README
    private static void log(McpSyncServerExchange exchange, LoggingLevel level, String message) {
        // Sent only if level >= the client's logging/setLevel (default INFO). Never log secrets:
        // these messages go to the client, not to a private server log.
        exchange.loggingNotification(LoggingMessageNotification.builder(level, message)
                .logger("catalogue.indexer").build());
    }
}
