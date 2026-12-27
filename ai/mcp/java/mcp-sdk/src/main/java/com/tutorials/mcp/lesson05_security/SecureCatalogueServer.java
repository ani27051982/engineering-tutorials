package com.tutorials.mcp.lesson05_security;

import java.util.Map;
import java.util.Set;

import com.tutorials.mcp.catalogue.BookCatalogue;
import com.tutorials.mcp.lesson01_firstserver.CatalogueServer;
import com.tutorials.mcp.lesson03_transports.HttpCatalogueServer;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;

/**
 * Lesson 05: the catalogue over HTTP with authentication, per-client scopes and handler-level input
 * validation.
 *
 * <p>Request path: Tomcat, then {@link BearerTokenValidator} (Origin/Host/token, 401/403/421), then
 * the transport's context extractor (token to {@link ClientPrincipal}, stored in the
 * {@code McpTransportContext}), then MCP: the list filter hides tools, the handler wrapper refuses
 * calls, and {@link InputGuard} checks arguments.
 *
 * @author Animesh Kumar Dubey
 */
public final class SecureCatalogueServer {

    /** Which scope each tool needs. Tools not listed are hidden from everyone. */
    public static final Map<String, String> SCOPES = Map.of(
            "search_books", ClientPrincipal.READ,
            "reserve_book", ClientPrincipal.RESERVE);

    /** Demo token for a read-only client (a chat assistant). */
    public static final String READER_TOKEN = "reader-token-0001";

    /** Demo token for a librarian client that may also reserve. */
    public static final String LIBRARIAN_TOKEN = "librarian-token-0002";

    private SecureCatalogueServer() {
    }

    /**
     * The demo token registry.
     *
     * @return a registry with a reader and a librarian
     */
    public static TokenRegistry demoTokens() {
        return new TokenRegistry()
                .register(READER_TOKEN, new ClientPrincipal("assistant", Set.of(ClientPrincipal.READ)))
                .register(LIBRARIAN_TOKEN, new ClientPrincipal("librarian-desk",
                        Set.of(ClientPrincipal.READ, ClientPrincipal.RESERVE)));
    }

    /**
     * Starts the secured server on a free local port.
     *
     * @param tokens    known tokens
     * @param catalogue the catalogue
     * @return the running server
     */
    public static HttpCatalogueServer start(TokenRegistry tokens, BookCatalogue catalogue) {
        var transport = HttpCatalogueServer.transportBuilder()
                .httpHeaderValidator(new BearerTokenValidator(tokens))
                // Runs per HTTP request; whatever it returns is what handlers see as transportContext().
                .contextExtractor(request -> tokens.resolve(request.getHeader("Authorization"))
                        .map(p -> McpTransportContext.create(Map.of(ClientPrincipal.CONTEXT_KEY, p)))
                        .orElse(McpTransportContext.EMPTY))
                .build();
        return HttpCatalogueServer.start(transport, spec -> build(spec, catalogue));
    }

    /**
     * Registers the guarded primitives.
     *
     * @param spec      server specification
     * @param catalogue the catalogue
     * @return the built server
     */
    public static McpSyncServer build(McpServer.SyncSpecification<?> spec, BookCatalogue catalogue) {
        return spec.serverInfo(CatalogueServer.NAME, CatalogueServer.VERSION)
                .instructions(CatalogueServer.INSTRUCTIONS)
                .capabilities(CatalogueServer.capabilities())
                // ScopedTools.require validates the arguments itself, after the scope check.
                .validateToolInputs(false)
                .tools(ScopedTools.require(ClientPrincipal.READ, guardedSearch(catalogue)),
                        ScopedTools.require(ClientPrincipal.RESERVE, guardedReserve(catalogue)))
                .resourceTemplates(ScopedTools.require(ClientPrincipal.READ, CatalogueServer.bookResource(catalogue)))
                .addToolFilter(ScopedTools.visibleFor(SCOPES))
                .build();
    }

    /**
     * {@code search_books} with handler-level cleaning of the query.
     *
     * @param catalogue the catalogue
     * @return the tool specification (same definition as lesson 01)
     */
    public static SyncToolSpecification guardedSearch(BookCatalogue catalogue) {
        return new SyncToolSpecification(CatalogueServer.searchBooks(catalogue).tool(), (exchange, request) -> {
            try {
                String query = InputGuard.text(request.arguments(), "query", 100);
                int limit = request.arguments().get("limit") instanceof Number n ? Math.min(10, Math.max(1, n.intValue()))
                        : 5;
                return CatalogueServer.searchResult(catalogue.search(query, limit));
            } catch (InputGuard.InvalidArgumentException e) {
                return invalid(e);
            }
        });
    }

    /**
     * {@code reserve_book} with allow-list validation of both ids.
     *
     * @param catalogue the catalogue
     * @return the tool specification (same definition as lesson 01)
     */
    public static SyncToolSpecification guardedReserve(BookCatalogue catalogue) {
        return new SyncToolSpecification(CatalogueServer.reserveBook(catalogue).tool(), (exchange, request) -> {
            try {
                String bookId = InputGuard.matching(request.arguments(), "book_id", CatalogueServer.BOOK_ID);
                String memberId = InputGuard.matching(request.arguments(), "member_id", CatalogueServer.MEMBER_ID);
                return CatalogueServer.reserve(catalogue, bookId, memberId);
            } catch (InputGuard.InvalidArgumentException e) {
                return invalid(e);
            }
        });
    }

    private static CallToolResult invalid(InputGuard.InvalidArgumentException e) {
        return CatalogueServer.error("Invalid argument: " + e.getMessage());
    }
}
