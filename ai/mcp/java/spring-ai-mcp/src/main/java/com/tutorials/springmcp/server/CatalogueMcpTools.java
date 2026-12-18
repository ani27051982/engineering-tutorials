package com.tutorials.springmcp.server;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.ai.mcp.annotation.McpArg;
import org.springframework.ai.mcp.annotation.McpPrompt;
import org.springframework.ai.mcp.annotation.McpResource;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

import com.tutorials.springmcp.catalogue.Book;
import com.tutorials.springmcp.catalogue.BookCatalogue;

import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.GetPromptResult;
import io.modelcontextprotocol.spec.McpSchema.PromptMessage;
import io.modelcontextprotocol.spec.McpSchema.Role;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import tools.jackson.databind.json.JsonMapper;

/**
 * The library catalogue as Spring AI MCP annotations: the same tools, resource and prompt that
 * {@code mcp-sdk} lesson 01 builds by hand with {@code McpServer.sync(...)}.
 *
 * <p>Spring AI's annotation scanner finds every bean with {@code @McpTool}, {@code @McpResource} or
 * {@code @McpPrompt} methods, builds the SDK specifications (JSON schema from the parameters, which
 * is why the build passes {@code -parameters}) and registers them with the auto-configured
 * {@code McpSyncServer}. This class never sees a transport.
 *
 * @author Animesh Kumar Dubey
 */
@Component
public class CatalogueMcpTools {

    /** Same id rules as the plain SDK server. Annotations cannot add a JSON Schema pattern: check here. */
    static final Pattern BOOK_ID = Pattern.compile("^B[0-9]{3}$");
    static final Pattern MEMBER_ID = Pattern.compile("^M-[0-9]{1,6}$");

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final BookCatalogue catalogue;

    /**
     * Creates the tools.
     *
     * @param catalogue the domain service
     */
    public CatalogueMcpTools(BookCatalogue catalogue) {
        this.catalogue = catalogue;
    }

    /**
     * {@code search_books}. Returns a {@link CallToolResult} built by hand, with text <b>and</b>
     * structured content: with {@code generateOutputSchema = true} Spring AI would send structured
     * content only, and Spring AI's own MCP client hands the model {@code content} only, so the
     * model would see an empty list.
     *
     * @param query words from the title or the author's name
     * @param limit maximum number of books (1 to 10, default 5)
     * @return matching books
     */
    @McpTool(name = "search_books", title = "Search the catalogue",
            description = "Find books by title or author. Returns id, title, author, year and availability.",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public CallToolResult searchBooks(
            @McpToolParam(description = "Words from the title or the author's name") String query,
            @McpToolParam(description = "Maximum number of books to return, 1 to 10", required = false)
            Integer limit) {
        String q = query == null ? "" : query.strip();
        if (q.isEmpty() || q.length() > 100) {
            return error("query must be 1 to 100 characters");
        }
        int max = limit == null ? 5 : limit;
        if (max < 1 || max > 10) {
            return error("limit must be between 1 and 10");
        }
        List<Book> books = catalogue.search(q, max);
        String text = books.isEmpty() ? "No matching books."
                : books.stream().map(CatalogueMcpTools::line).collect(Collectors.joining("\n"));
        return CallToolResult.builder()
                .addTextContent(text)
                .structuredContent(Map.of("books", books.stream().map(CatalogueMcpTools::asMap).toList()))
                .isError(false)
                .build();
    }

    /**
     * {@code reserve_book}. Business failures come back as {@code isError} results the model can
     * read and recover from.
     *
     * <p>Gotcha: the JSON property names come from the Java parameter names ({@code @McpToolParam}
     * has no name attribute), so the parameters are written in snake_case to keep the same wire
     * contract as the plain SDK server.
     *
     * @param book_id   catalogue id from search_books, for example B001
     * @param member_id library member id, for example M-1
     * @return confirmation, or an error result
     */
    @McpTool(name = "reserve_book", title = "Reserve a book",
            description = "Reserve an available book for a library member.",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false,
                    idempotentHint = false, openWorldHint = false))
    public CallToolResult reserveBook(
            @McpToolParam(description = "Catalogue id from search_books, for example B001") String book_id,
            @McpToolParam(description = "Library member id, for example M-1") String member_id) {
        if (book_id == null || !BOOK_ID.matcher(book_id).matches()) {
            return error("book_id must look like B001");
        }
        if (member_id == null || !MEMBER_ID.matcher(member_id).matches()) {
            return error("member_id must look like M-1");
        }
        try {
            BookCatalogue.Reservation r = catalogue.reserve(book_id, member_id);
            return CallToolResult.builder().addTextContent("Reserved " + r.book().title() + " for member "
                    + member_id + " (reservation " + r.reservationId() + ")").isError(false).build();
        } catch (BookCatalogue.ReservationException e) {
            return error(e.getMessage());
        }
    }

    /**
     * Resource template {@code catalogue://books/{id}}. Gotcha: Spring AI binds URI variables to the
     * method's parameters by <b>position</b>, not by name.
     *
     * @param id the book id from the URI
     * @return the book as JSON
     */
    @McpResource(uri = "catalogue://books/{id}", name = "book", title = "Book by id",
            description = "A single book by catalogue id, as JSON", mimeType = "application/json")
    public String book(String id) {
        Book book = catalogue.find(id).orElseThrow(() -> McpError.builder(McpSchema.ErrorCodes.RESOURCE_NOT_FOUND)
                .message("Resource not found").data("No book with id " + id).build());
        return JSON.writeValueAsString(asMap(book));
    }

    /**
     * Prompt {@code summarise_book}.
     *
     * @param bookId   the book to summarise
     * @param audience children or adults (default adults)
     * @return the prompt messages
     */
    @McpPrompt(name = "summarise_book", title = "Summarise a book",
            description = "Ask the model for a spoiler-free summary of one book")
    public GetPromptResult summariseBook(
            @McpArg(name = "book_id", description = "Catalogue id, for example B001", required = true) String bookId,
            @McpArg(name = "audience", description = "children or adults (default adults)") String audience) {
        Book book = catalogue.find(bookId).orElseThrow(() -> McpError.builder(McpSchema.ErrorCodes.INVALID_PARAMS)
                .message("No book with id " + bookId).build());
        String who = "children".equals(audience) ? "children" : "adults";
        String text = "Summarise \"" + book.title() + "\" by " + book.author() + " in three sentences for " + who
                + ". Do not reveal the ending.";
        return GetPromptResult.builder(List.of(PromptMessage.builder(Role.USER, TextContent.builder(text).build())
                .build())).description("Summary of " + book.title() + " for " + who).build();
    }

    static String line(Book b) {
        return b.id() + " | " + b.title() + " | " + b.author() + " | " + b.year() + " | "
                + (b.available() ? "available" : "on loan");
    }

    static Map<String, Object> asMap(Book b) {
        // LinkedHashMap, not Map.of: Map.of iteration order changes from one JVM run to the next,
        // and so would the JSON this resource returns.
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", b.id());
        map.put("title", b.title());
        map.put("author", b.author());
        map.put("year", b.year());
        map.put("available", b.available());
        return map;
    }

    private static CallToolResult error(String message) {
        return CallToolResult.builder().addTextContent(message).isError(true).build();
    }
}
