package regression;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.context.ConfigurableApplicationContext;

import com.tutorials.springmcp.client.AssistantApplication;
import com.tutorials.springmcp.demo.SpringMcpDemo;
import com.tutorials.springmcp.server.CatalogueServerApplication;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import support.Golden;

/**
 * Pins what Spring AI generates from the annotations (tool schemas, capabilities, templates,
 * prompts) and what the model is shown, so a Spring AI upgrade that changes either is caught.
 * Rewrite the files only on purpose: {@code make golden}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SpringContractGoldenTest {

    private ConfigurableApplicationContext server;
    private ConfigurableApplicationContext client;

    @BeforeAll
    void start() {
        server = CatalogueServerApplication.start(0);
        client = AssistantApplication.start(SpringMcpDemo.baseUrl(server), false);
    }

    @AfterAll
    void stop() {
        client.close();
        server.close();
    }

    @Test
    void toolListGeneratedFromAnnotations() {
        List<Tool> tools = AssistantApplication.mcpClient(client).listTools().tools().stream()
                .sorted(Comparator.comparing(Tool::name)).toList();
        Golden.assertJsonMatches("tools.json", tools);
    }

    @Test
    void serverSurface() {
        McpSyncClient mcp = AssistantApplication.mcpClient(client);
        Map<String, Object> surface = new LinkedHashMap<>();
        surface.put("serverInfo", mcp.getServerInfo());
        surface.put("capabilities", mcp.getServerCapabilities());
        surface.put("resourceTemplates", mcp.listResourceTemplates().resourceTemplates());
        surface.put("prompts", mcp.listPrompts().prompts());
        Golden.assertJsonMatches("surface.json", surface);
    }

    @Test
    void toolDefinitionsTheModelSees() {
        ToolCallback[] callbacks = client.getBean(SyncMcpToolCallbackProvider.class).getToolCallbacks();
        List<Map<String, Object>> definitions = Arrays.stream(callbacks).map(ToolCallback::getToolDefinition)
                .sorted(Comparator.comparing(d -> d.name()))
                .map(d -> Map.<String, Object>of("name", d.name(), "description", d.description(),
                        "inputSchema", Golden.parse(d.inputSchema())))
                .toList();
        Golden.assertJsonMatches("model_tool_definitions.json", definitions);
    }

    @Test
    void theModelReceivesTextContentNotJustStructuredContent() {
        // Spring AI's MCP tool callback returns the JSON of CallToolResult.content only (and without
        // the "type" field). A tool that sent structured content alone would reach the model as "[]".
        ToolCallback search = Arrays.stream(client.getBean(SyncMcpToolCallbackProvider.class).getToolCallbacks())
                .filter(c -> c.getToolDefinition().name().equals("search_books")).findFirst().orElseThrow();
        assertThat(search.call("{\"query\":\"dune\"}"))
                .isEqualTo("[{\"text\":\"B001 | Dune | Frank Herbert | 1965 | available\"}]");
    }
}
