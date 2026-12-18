package com.tutorials.mcp.lesson01_firstserver;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import com.tutorials.mcp.catalogue.Book;
import com.tutorials.mcp.catalogue.BookCatalogue;
import com.tutorials.mcp.support.Json;

import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures.SyncPromptSpecification;
import io.modelcontextprotocol.server.McpServerFeatures.SyncResourceSpecification;
import io.modelcontextprotocol.server.McpServerFeatures.SyncResourceTemplateSpecification;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.ErrorCodes;
import io.modelcontextprotocol.spec.McpSchema.GetPromptResult;
import io.modelcontextprotocol.spec.McpSchema.Prompt;
import io.modelcontextprotocol.spec.McpSchema.PromptArgument;
import io.modelcontextprotocol.spec.McpSchema.PromptMessage;
import io.modelcontextprotocol.spec.McpSchema.ReadResourceResult;
import io.modelcontextprotocol.spec.McpSchema.Resource;
import io.modelcontextprotocol.spec.McpSchema.ResourceTemplate;
import io.modelcontextprotocol.spec.McpSchema.Role;
import io.modelcontextprotocol.spec.McpSchema.ServerCapabilities;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.TextResourceContents;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import io.modelcontextprotocol.spec.McpSchema.ToolAnnotations;

/**
 * Lesson 01: the library catalogue as an MCP server, built with the SDK's programmatic API.
 *
 * <p>It exposes all three server primitives:
 * <ul>
 *   <li><b>tools</b> (model-controlled actions): {@code search_books} (read-only, with an output
 *       schema and structured content) and {@code reserve_book} (a write);</li>
 *   <li><b>resources</b> (application-controlled context): the static {@code catalogue://books} and
 *       the template {@code catalogue://books/{id}};</li>
 *   <li><b>prompts</b> (user-controlled templates): {@code summarise_book}.</li>
 * </ul>
 *
 * <p>The same definitions are reused by every later lesson: only the transport and the extras
 * change. Everything here is transport-agnostic: {@link #build(McpServer.SyncSpecification, BookCatalogue)}
 * accepts a specification created from stdio, HTTP or the in-memory transport.
 *
 * @author Animesh Kumar Dubey
 */
public final class CatalogueServer {

    /** Server name reported in {@code initialize}. */
    public static final String NAME = "library-catalogue";

    /** Server version reported in {@code initialize}. */
    public static final String VERSION = "1.0.0";

    /** Prefix of every book resource URI. */
    public static final String BOOK_URI_PREFIX = "catalogue://books/";

    /** URI of the static resource that lists the whole catalogue. */
    public static final String ALL_BOOKS_URI = "catalogue://books";

    /** Shape of a catalogue id; enforced by the input schema and again in code. */
    public static final Pattern BOOK_ID = Pattern.compile("^B[0-9]{3}$");

    /** Shape of a member id. */
    public static final Pattern MEMBER_ID = Pattern.compile("^M-[0-9]{1,6}$");

    /** Sent to the client in {@code initialize}; hosts typically add it to the system prompt. */
    public static final String INSTRUCTIONS = "Library catalogue. Call search_books first to find a book id "
            + "(ids look like B001), then reserve_book with that id and the member id.";

    private CatalogueServer() {
    }

    /**
     * Registers every tool, resource and prompt on a server specification and builds it.
     *
     * @param spec      a specification from {@code McpServer.sync(...)} for any transport
     * @param catalogue the domain service behind the tools
     * @return the running server
     */
    public static McpSyncServer build(McpServer.SyncSpecification<?> spec, BookCatalogue catalogue) {
        return configure(spec, catalogue).build();
    }

    /**
     * Registers every tool, resource and prompt without building, so later lessons can add more
     * (tools, filters) before {@code build()}.
     *
     * @param spec      a specification from {@code McpServer.sync(...)} for any transport
     * @param catalogue the domain service behind the tools
     * @return the same specification, configured
     */
    public static McpServer.SyncSpecification<?> configure(McpServer.SyncSpecification<?> spec,
            BookCatalogue catalogue) {
        return spec
                .serverInfo(NAME, VERSION)
                .instructions(INSTRUCTIONS)
                // Explicit capabilities. The SDK's default derives "resources" from static resources
                // only, so a server with nothing but templates would not answer resources/read.
                .capabilities(capabilities())
                .tools(searchBooks(catalogue), reserveBook(catalogue))
                .resources(allBooksResource(catalogue))
                .resourceTemplates(bookResource(catalogue))
                .prompts(summariseBookPrompt(catalogue));
    }

    /**
     * What this server advertises in {@code initialize}.
     *
     * @return tools, resources, prompts and logging, with no change notifications
     */
    @SuppressWarnings("deprecation") // logging is deprecated from protocol 2026-07-28 (SEP-2577), see lesson 04
    public static ServerCapabilities capabilities() {
        return ServerCapabilities.builder()
                .tools(false)
                .resources(false, false)
                .prompts(false)
                .logging()
                .build();
    }

    // ------------------------------------------------------------------------------------------
    // Tools
    // ------------------------------------------------------------------------------------------

    /**
     * JSON Schema of one book, shared by the output schema and the resource.
     *
     * @return a JSON Schema object as a map
     */
    public static Map<String, Object> bookSchema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("id", Map.of("type", "string"));
        props.put("title", Map.of("type", "string"));
        props.put("author", Map.of("type", "string"));
        props.put("year", Map.of("type", "integer"));
        props.put("available", Map.of("type", "boolean"));
        return Map.of("type", "object", "properties", props,
                "required", List.of("id", "title", "author", "year", "available"));
    }

    /**
     * {@code search_books}: read-only search with a strict input schema and an output schema.
     *
     * @param catalogue the catalogue
     * @return the tool specification
     */
    public static SyncToolSpecification searchBooks(BookCatalogue catalogue) {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("query", Map.of("type", "string", "minLength", 1, "maxLength", 100,
                "description", "Words from the title or the author's name"));
        properties.put("limit", Map.of("type", "integer", "minimum", 1, "maximum", 10, "default", 5,
                "description", "Maximum number of books to return"));
        // Strict schema: unknown arguments are rejected instead of silently ignoring a typo like "qeury".
        Tool tool = Tool.builder("search_books", objectSchema(properties, List.of("query")))
                .title("Search the catalogue")
                .description("Find books by title or author. Returns id, title, author, year and availability.")
                .outputSchema(Map.of("type", "object",
                        "properties", Map.of("books", Map.of("type", "array", "items", bookSchema())),
                        "required", List.of("books")))
                .annotations(ToolAnnotations.builder().readOnlyHint(true).openWorldHint(false).build())
                .build();
        return SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    Map<String, Object> args = request.arguments();
                    String query = String.valueOf(args.get("query"));
                    int limit = args.get("limit") instanceof Number n ? n.intValue() : 5;
                    List<Book> found = catalogue.search(query, limit);
                    return searchResult(found);
                })
                .build();
    }

    /**
     * Builds a {@code search_books} result: structured content for programs, text for the model.
     *
     * @param books the books found
     * @return the tool result
     */
    public static CallToolResult searchResult(List<Book> books) {
        List<Object> asMaps = books.stream().map(b -> (Object) Json.convert(b, Map.class)).toList();
        String text = books.isEmpty() ? "No matching books."
                : String.join("\n", books.stream().map(CatalogueServer::line).toList());
        return CallToolResult.builder()
                // Structured content must match the output schema; the SDK validates it.
                .structuredContent(Map.of("books", asMaps))
                // Text for clients and models that ignore structured content (spec: SHOULD include both).
                .addTextContent(text)
                .isError(false)
                .build();
    }

    /**
     * One-line, model-friendly description of a book.
     *
     * @param b the book
     * @return for example {@code B001 | Dune | Frank Herbert | 1965 | available}
     */
    public static String line(Book b) {
        return b.id() + " | " + b.title() + " | " + b.author() + " | " + b.year() + " | "
                + (b.available() ? "available" : "on loan");
    }

    /**
     * {@code reserve_book}: a write. Business failures come back as a tool result with
     * {@code isError=true} (the model can read it and recover), not as a protocol error.
     *
     * @param catalogue the catalogue
     * @return the tool specification
     */
    public static SyncToolSpecification reserveBook(BookCatalogue catalogue) {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("book_id", Map.of("type", "string", "pattern", BOOK_ID.pattern(),
                "description", "Catalogue id from search_books, for example B001"));
        properties.put("member_id", Map.of("type", "string", "pattern", MEMBER_ID.pattern(),
                "description", "Library member id, for example M-1"));
        Tool tool = Tool.builder("reserve_book", objectSchema(properties, List.of("book_id", "member_id")))
                .title("Reserve a book")
                .description("Reserve an available book for a library member.")
                // Hints only: a client must not trust them from an untrusted server (lesson 05).
                .annotations(ToolAnnotations.builder()
                        .readOnlyHint(false).destructiveHint(false).idempotentHint(false).openWorldHint(false)
                        .build())
                .build();
        return SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> reserve(catalogue,
                        String.valueOf(request.arguments().get("book_id")),
                        String.valueOf(request.arguments().get("member_id"))))
                .build();
    }

    /**
     * Shared body of every {@code reserve_book} variant in the lessons.
     *
     * @param catalogue the catalogue
     * @param bookId    catalogue id
     * @param memberId  member id
     * @return a success or an {@code isError} result
     */
    public static CallToolResult reserve(BookCatalogue catalogue, String bookId, String memberId) {
        try {
            BookCatalogue.Reservation r = catalogue.reserve(bookId, memberId);
            return CallToolResult.builder()
                    .addTextContent("Reserved " + r.book().title() + " for member " + memberId
                            + " (reservation " + r.reservationId() + ")")
                    .isError(false)
                    .build();
        } catch (BookCatalogue.ReservationException e) {
            return error(e.getMessage());
        }
    }

    /**
     * A tool-level error result.
     *
     * @param message text the model will read
     * @return a result with {@code isError=true}
     */
    public static CallToolResult error(String message) {
        return CallToolResult.builder().addTextContent(message).isError(true).build();
    }

    // ------------------------------------------------------------------------------------------
    // Resources
    // ------------------------------------------------------------------------------------------

    /**
     * The static resource {@code catalogue://books}: the whole catalogue as JSON.
     *
     * @param catalogue the catalogue
     * @return the resource specification
     */
    public static SyncResourceSpecification allBooksResource(BookCatalogue catalogue) {
        Resource resource = Resource.builder(ALL_BOOKS_URI, "all_books")
                .title("Whole catalogue")
                .description("Every book in the catalogue as a JSON array")
                .mimeType("application/json")
                .build();
        return new SyncResourceSpecification(resource, (exchange, request) -> ReadResourceResult.builder(
                List.of(TextResourceContents.builder(ALL_BOOKS_URI, Json.compact(catalogue.all()))
                        .mimeType("application/json").build()))
                .build());
    }

    /**
     * The resource template {@code catalogue://books/{id}}: one book as JSON.
     *
     * @param catalogue the catalogue
     * @return the template specification
     */
    public static SyncResourceTemplateSpecification bookResource(BookCatalogue catalogue) {
        ResourceTemplate template = ResourceTemplate.builder(BOOK_URI_PREFIX + "{id}", "book")
                .title("One book")
                .description("A single book by catalogue id, as JSON")
                .mimeType("application/json")
                .build();
        return new SyncResourceTemplateSpecification(template, (exchange, request) -> {
            Book book = requireBook(catalogue, request.uri().substring(BOOK_URI_PREFIX.length()));
            return ReadResourceResult.builder(List.of(
                    TextResourceContents.builder(request.uri(), Json.compact(book))
                            .mimeType("application/json").build()))
                    .build();
        });
    }

    /**
     * Finds a book or fails with the JSON-RPC error the spec reserves for missing resources.
     *
     * @param catalogue the catalogue
     * @param id        id taken from a URI or prompt argument (untrusted)
     * @return the book
     * @throws McpError {@code -32002} if the id is malformed or unknown
     */
    public static Book requireBook(BookCatalogue catalogue, String id) {
        // Validate before using: the id comes straight from the client.
        if (id == null || !BOOK_ID.matcher(id).matches()) {
            throw McpError.builder(ErrorCodes.RESOURCE_NOT_FOUND).message("Resource not found")
                    .data("Malformed book id").build();
        }
        return catalogue.find(id).orElseThrow(() -> McpError.builder(ErrorCodes.RESOURCE_NOT_FOUND)
                .message("Resource not found").data("No book with id " + id).build());
    }

    // ------------------------------------------------------------------------------------------
    // Prompts
    // ------------------------------------------------------------------------------------------

    /**
     * {@code summarise_book}: a prompt template that embeds the book resource.
     *
     * @param catalogue the catalogue
     * @return the prompt specification
     */
    public static SyncPromptSpecification summariseBookPrompt(BookCatalogue catalogue) {
        Prompt prompt = Prompt.builder("summarise_book")
                .title("Summarise a book")
                .description("Ask the model for a spoiler-free summary of one book")
                .arguments(List.of(
                        PromptArgument.builder("book_id").description("Catalogue id, for example B001")
                                .required(true).build(),
                        PromptArgument.builder("audience").description("children or adults (default adults)")
                                .required(false).build()))
                .build();
        return new SyncPromptSpecification(prompt, (exchange, request) -> {
            Map<String, Object> args = request.arguments() == null ? Map.of() : request.arguments();
            Object rawId = args.get("book_id");
            if (rawId == null) {
                throw McpError.builder(ErrorCodes.INVALID_PARAMS).message("Missing required argument book_id")
                        .build();
            }
            Book book = requireBook(catalogue, String.valueOf(rawId));
            String audience = "children".equals(args.get("audience")) ? "children" : "adults";
            String instruction = "Summarise \"" + book.title() + "\" by " + book.author() + " in three sentences for "
                    + audience + ". Do not reveal the ending.";
            return GetPromptResult.builder(List.of(
                    PromptMessage.builder(Role.USER, TextContent.builder(instruction).build()).build(),
                    // Embedding the resource gives the model the facts without a second round trip.
                    PromptMessage.builder(Role.USER, McpSchema.EmbeddedResource.builder(
                            TextResourceContents.builder(BOOK_URI_PREFIX + book.id(), Json.compact(book))
                                    .mimeType("application/json").build())
                            .build()).build()))
                    .description("Summary of " + book.title() + " for " + audience)
                    .build();
        });
    }

    /**
     * A JSON Schema for an object with exactly these properties, unknown ones rejected.
     *
     * @param properties property name to property schema
     * @param required   names the caller must send
     * @return the schema as a map
     */
    public static Map<String, Object> objectSchema(Map<String, Object> properties, List<String> required) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", required);
        schema.put("additionalProperties", false);
        return schema;
    }
}
