package com.tutorials.mcp.lesson02_client;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.tutorials.mcp.catalogue.Book;
import com.tutorials.mcp.support.Json;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.ListToolsResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.TextResourceContents;
import io.modelcontextprotocol.spec.McpSchema.Tool;

/**
 * Lesson 02: a small typed facade over {@link McpSyncClient} for the catalogue server.
 *
 * <p>The raw client speaks in protocol types ({@code CallToolResult}, {@code Content}, maps). Real
 * applications almost always wrap it like this, so the rest of the code deals in domain types and the
 * two kinds of failure stay distinct:
 * <ul>
 *   <li>a <b>protocol error</b> (unknown tool, malformed request, server crash) is thrown by the SDK
 *       as {@code McpError};</li>
 *   <li>a <b>tool error</b> ({@code isError=true}) is a normal result the model is meant to read; this
 *       facade turns it into {@link ToolFailedException} for application code.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class CatalogueClient {

    /** A tool answered with {@code isError=true}. */
    public static final class ToolFailedException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        /**
         * Creates the exception.
         *
         * @param message the tool's own error text
         */
        public ToolFailedException(String message) {
            super(message);
        }
    }

    private final McpSyncClient client;

    /**
     * Wraps an initialised client.
     *
     * @param client a client on which {@code initialize()} has already been called
     */
    public CatalogueClient(McpSyncClient client) {
        this.client = client;
    }

    /** Pages of {@code tools/list} we follow before giving up. */
    public static final int MAX_PAGES = 100;

    /**
     * Every tool, following {@code nextCursor}. {@code listTools(cursor)} returns one page. The SDK's
     * {@code listTools()} without an argument follows the cursors too, but for as long as the server
     * sends one; here a server that never ends its list is an error.
     *
     * @param client an initialised client
     * @return all tools, in server order
     */
    public static List<Tool> allTools(McpSyncClient client) {
        return allTools((String cursor) -> client.listTools(cursor));
    }

    /**
     * The same loop over any source of pages.
     *
     * @param fetchPage returns the page for a cursor ({@code null} for the first page)
     * @return all tools, in server order
     */
    public static List<Tool> allTools(Function<String, ListToolsResult> fetchPage) {
        List<Tool> tools = new ArrayList<>();
        String cursor = null;
        for (int i = 0; i < MAX_PAGES; i++) {
            ListToolsResult page = fetchPage.apply(cursor);
            tools.addAll(page.tools());
            cursor = page.nextCursor();
            if (cursor == null) {
                return tools;
            }
        }
        throw new IllegalStateException("tools/list did not finish after " + MAX_PAGES + " pages");
    }

    /**
     * Calls {@code search_books} and decodes the structured content.
     *
     * @param query free text
     * @param limit maximum results
     * @return the books found
     */
    public List<Book> searchBooks(String query, int limit) {
        CallToolResult result = call("search_books", Map.of("query", query, "limit", limit));
        // Prefer structured content: it is typed and validated against the tool's output schema.
        Map<?, ?> structured = Json.convert(result.structuredContent(), Map.class);
        List<?> books = (List<?>) structured.get("books");
        return books.stream().map(b -> Json.convert(b, Book.class)).toList();
    }

    /**
     * Calls {@code reserve_book}.
     *
     * @param bookId   catalogue id
     * @param memberId member id
     * @return the confirmation text
     * @throws ToolFailedException when the tool reports an error
     */
    public String reserve(String bookId, String memberId) {
        return text(call("reserve_book", Map.of("book_id", bookId, "member_id", memberId)));
    }

    /**
     * Reads {@code catalogue://books/{id}}.
     *
     * @param id catalogue id
     * @return the book
     */
    public Book book(String id) {
        var result = client.readResource(McpSchema.ReadResourceRequest.builder("catalogue://books/" + id).build());
        TextResourceContents contents = (TextResourceContents) result.contents().get(0);
        return Json.convert(Json.parse(contents.text()), Book.class);
    }

    private CallToolResult call(String tool, Map<String, Object> arguments) {
        CallToolResult result = client.callTool(CallToolRequest.builder(tool).arguments(arguments).build());
        if (Boolean.TRUE.equals(result.isError())) {
            throw new ToolFailedException(text(result));
        }
        return result;
    }

    /**
     * Joins every text block of a tool result.
     *
     * @param result a tool result
     * @return the text, blocks separated by newlines
     */
    public static String text(CallToolResult result) {
        return result.content().stream()
                .filter(TextContent.class::isInstance)
                .map(c -> ((TextContent) c).text())
                .collect(Collectors.joining("\n"));
    }
}
