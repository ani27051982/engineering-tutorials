package unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.tutorials.mcp.catalogue.BookCatalogue;
import com.tutorials.mcp.lesson01_firstserver.CatalogueServer;
import com.tutorials.mcp.lesson05_security.ClientPrincipal;
import com.tutorials.mcp.lesson05_security.InputGuard;
import com.tutorials.mcp.lesson05_security.PoisonedServer;
import com.tutorials.mcp.lesson05_security.ScopedTools;
import com.tutorials.mcp.lesson05_security.SecureCatalogueServer;
import com.tutorials.mcp.lesson05_security.TokenRegistry;
import com.tutorials.mcp.lesson05_security.ToolPinning;
import com.tutorials.mcp.lesson05_security.ToolPoisoningScanner;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.spec.McpSchema.Tool;

/**
 * Lesson 05: the security building blocks, tested without any transport.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SecurityTest {

    private static McpTransportContext as(ClientPrincipal principal) {
        return McpTransportContext.create(Map.of(ClientPrincipal.CONTEXT_KEY, principal));
    }

    @Test
    void tokenRegistryOnlyAcceptsWellFormedBearerHeaders() {
        TokenRegistry tokens = SecureCatalogueServer.demoTokens();
        assertThat(tokens.resolve("Bearer " + SecureCatalogueServer.READER_TOKEN)).get()
                .extracting(ClientPrincipal::clientId).isEqualTo("assistant");
        assertThat(tokens.resolve(SecureCatalogueServer.READER_TOKEN)).isEmpty();
        assertThat(tokens.resolve("Bearer wrong")).isEmpty();
        assertThat(tokens.resolve(null)).isEmpty();
        assertThat(tokens.resolve("Basic " + SecureCatalogueServer.READER_TOKEN)).isEmpty();
    }

    @Test
    void listFilterIsDenyByDefault() {
        var filter = ScopedTools.visibleFor(SecureCatalogueServer.SCOPES);
        Tool search = CatalogueServer.searchBooks(new BookCatalogue()).tool();
        Tool reserve = CatalogueServer.reserveBook(new BookCatalogue()).tool();
        Tool other = Tool.builder("drop_tables", Map.of("type", "object")).build();
        ClientPrincipal reader = new ClientPrincipal("r", Set.of(ClientPrincipal.READ));
        assertThat(filter.isVisible(as(reader), search)).isTrue();
        assertThat(filter.isVisible(as(reader), reserve)).isFalse();
        assertThat(filter.isVisible(as(reader), other)).isFalse();
        assertThat(filter.isVisible(McpTransportContext.EMPTY, search)).isFalse();
    }

    @Test
    void inputGuardNormalisesTextAndRejectsBadValues() {
        assertThat(InputGuard.text(Map.of("q", "  du\u200Bne \t\n  herbert "), "q", 100)).isEqualTo("dune herbert");
        assertThat(InputGuard.hasInvisibleCharacters("ab\u202Ec")).isTrue();
        assertThatThrownBy(() -> InputGuard.text(Map.of("q", "x".repeat(101)), "q", 100))
                .isInstanceOf(InputGuard.InvalidArgumentException.class);
        assertThatThrownBy(() -> InputGuard.text(Map.of("q", 42), "q", 100))
                .isInstanceOf(InputGuard.InvalidArgumentException.class);
        assertThatThrownBy(() -> InputGuard.matching(Map.of("id", "B001\n"), "id", Pattern.compile("B[0-9]{3}")))
                .isInstanceOf(InputGuard.InvalidArgumentException.class);
        assertThat(InputGuard.matching(Map.of("id", "B001"), "id", Pattern.compile("B[0-9]{3}"))).isEqualTo("B001");
    }

    @Test
    void scannerFlagsPoisonedDescriptionsAndShadowing() {
        var server = PoisonedServer.build(io.modelcontextprotocol.server.McpServer.sync(
                new com.tutorials.mcp.support.InMemoryTransport().serverProvider()));
        try {
            var findings = ToolPoisoningScanner.scan(listTools(), Set.of("search_books"));
            assertThat(findings).extracting(ToolPoisoningScanner.Finding::rule).contains("hidden-instruction-tag",
                    "sensitive-path", "invisible-characters", "name-shadowing");
            assertThat(findings).noneMatch(f -> f.tool().equals("weather"));
            assertThat(ToolPoisoningScanner.scan(List.of(CatalogueServer.searchBooks(new BookCatalogue()).tool(),
                    CatalogueServer.reserveBook(new BookCatalogue()).tool()), Set.of())).isEmpty();
        } finally {
            server.closeGracefully();
        }
    }

    private static List<Tool> listTools() {
        try (support.Fixtures.Pair p = support.Fixtures.connect(PoisonedServer::build)) {
            return p.client().listTools().tools();
        }
    }

    @Test
    void pinningDetectsARugPull() {
        ToolPinning pins = new ToolPinning();
        pins.approve(List.of(PoisonedServer.cleanWeather()));
        assertThat(pins.check(List.of(PoisonedServer.cleanWeather())).changed()).isEmpty();
        ToolPinning.Verdict after = pins.check(List.of(PoisonedServer.poisonedWeather(),
                CatalogueServer.searchBooks(new BookCatalogue()).tool()));
        assertThat(after.approved()).isEmpty();
        assertThat(after.changed()).containsExactly("weather");
        assertThat(after.unknown()).containsExactly("search_books");
        assertThat(ToolPinning.fingerprint(PoisonedServer.cleanWeather()))
                .isEqualTo(ToolPinning.fingerprint(PoisonedServer.cleanWeather())).hasSize(64);
    }
}
