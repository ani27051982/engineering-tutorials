package regression;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.tutorials.mcp.catalogue.BookCatalogue;
import com.tutorials.mcp.lesson02_client.CatalogueClient;
import com.tutorials.mcp.lesson04_advancedfeatures.AdvancedCatalogueServer;
import com.tutorials.mcp.lesson05_security.ToolPinning;

import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.GetPromptRequest;
import io.modelcontextprotocol.spec.McpSchema.ReadResourceRequest;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import support.Fixtures;
import support.Golden;

/**
 * Pins the server's public contract: what a client (and the model behind it) sees. A change here is
 * a breaking change for every host that cached, pinned or prompted with the old definitions.
 * Rewrite the files only on purpose: {@code make golden}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class ContractGoldenTest {

    @Test
    void baseToolList() {
        try (Fixtures.Pair p = Fixtures.catalogue(new BookCatalogue())) {
            Golden.assertJsonMatches("tools_base.json", CatalogueClient.allTools(p.client()));
        }
    }

    @Test
    void advancedToolList() {
        try (Fixtures.Pair p = Fixtures.connect(spec -> AdvancedCatalogueServer.build(spec, new BookCatalogue()))) {
            Golden.assertJsonMatches("tools_advanced.json", CatalogueClient.allTools(p.client()));
        }
    }

    @Test
    void resourcesTemplatesAndPrompts() {
        try (Fixtures.Pair p = Fixtures.catalogue(new BookCatalogue())) {
            Map<String, Object> surface = new LinkedHashMap<>();
            surface.put("serverInfo", p.client().getServerInfo());
            surface.put("capabilities", p.client().getServerCapabilities());
            surface.put("resources", p.client().listResources().resources());
            surface.put("resourceTemplates", p.client().listResourceTemplates().resourceTemplates());
            surface.put("prompts", p.client().listPrompts().prompts());
            Golden.assertJsonMatches("surface.json", surface);
        }
    }

    @Test
    void toolOutputs() {
        try (Fixtures.Pair p = Fixtures.catalogue(new BookCatalogue())) {
            Map<String, Object> outputs = new LinkedHashMap<>();
            outputs.put("search the", p.client().callTool(CallToolRequest.builder("search_books")
                    .arguments(Map.of("query", "the", "limit", 3)).build()));
            outputs.put("search nothing", p.client().callTool(CallToolRequest.builder("search_books")
                    .arguments(Map.of("query", "zzz")).build()));
            outputs.put("reserve B003", p.client().callTool(CallToolRequest.builder("reserve_book")
                    .arguments(Map.of("book_id", "B003", "member_id", "M-12")).build()));
            outputs.put("reserve B003 again", p.client().callTool(CallToolRequest.builder("reserve_book")
                    .arguments(Map.of("book_id", "B003", "member_id", "M-13")).build()));
            outputs.put("read B003", p.client().readResource(ReadResourceRequest.builder("catalogue://books/B003").build()));
            outputs.put("prompt B001", p.client().getPrompt(GetPromptRequest.builder("summarise_book")
                    .arguments(Map.of("book_id", "B001", "audience", "adults")).build()));
            Golden.assertJsonMatches("tool_outputs.json", outputs);
        }
    }

    @Test
    void toolFingerprints() {
        // What a host pins at approval time (lesson 05). If this file changes, every pinned client
        // will flag the tools as changed: bump the server version and tell users why.
        try (Fixtures.Pair p = Fixtures.connect(spec -> AdvancedCatalogueServer.build(spec, new BookCatalogue()))) {
            Map<String, String> pins = new TreeMap<>();
            List<Tool> tools = CatalogueClient.allTools(p.client());
            tools.forEach(t -> pins.put(t.name(), ToolPinning.fingerprint(t)));
            Golden.assertJsonMatches("tool_fingerprints.json", pins);
        }
    }
}
