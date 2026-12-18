package integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.tutorials.langchain4j.fakes.FakeChatModel;
import com.tutorials.langchain4j.lesson08_agentsmcp.AgentsModel;
import com.tutorials.langchain4j.lesson08_agentsmcp.McpBasics;
import com.tutorials.langchain4j.lesson08_agentsmcp.ShopAgents;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.agentic.AgenticServices;
import dev.langchain4j.agentic.UntypedAgent;
import dev.langchain4j.mcp.client.McpClient;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.agentic.Agent;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

/**
 * Lesson 08 end to end: a real child process speaking MCP over stdio, its tools used directly,
 * through an AI service, and inside an agentic sequence. One server process for the class.
 *
 * <p>Author: Animesh Kumar Dubey
 */
@Tag("integration")
class McpStdioIntegrationTest {

    private static McpClient client;

    /** An AI agent whose tools come from MCP, used as the first step of a sequence. */
    public interface StockChecker {
        @SystemMessage("You check stock with the warehouse tools.")
        @UserMessage("Is {{sku}} in stock?")
        @Agent(name = "stockChecker", description = "Checks warehouse stock for a SKU", outputKey = "facts")
        String check(@V("sku") String sku);
    }

    @BeforeAll
    static void startServer() {
        client = McpBasics.client(McpBasics.serverCommand(McpBasics.currentClasspath()));
    }

    @AfterAll
    static void stopServer() throws Exception {
        if (client != null) {
            client.close();
        }
    }

    @Test
    void listsTheServersToolsWithTheirSchemas() {
        List<ToolSpecification> tools = client.listTools();
        assertThat(tools).extracting(ToolSpecification::name).containsExactlyInAnyOrder("stock_level", "shipping_quote");
        ToolSpecification quote = tools.stream().filter(t -> t.name().equals("shipping_quote")).findFirst().orElseThrow();
        assertThat(quote.parameters().required()).containsExactlyInAnyOrder("country", "weightKg");
    }

    @Test
    void executesAToolDirectly() {
        String text = client.executeTool(ToolExecutionRequest.builder().id("t1").name("stock_level")
                .arguments("{\"sku\":\"BEAM-800\"}").build()).resultText();
        assertThat(text).isEqualTo("BEAM-800: 0 units in stock");
    }

    @Test
    void protocolErrorsBecomeExceptions() {
        assertThatThrownBy(() -> client.executeTool(ToolExecutionRequest.builder().id("t2").name("no_such_tool")
                .arguments("{}").build()))
                .hasMessageContaining("Unknown tool: no_such_tool");
    }

    @Test
    void aiServiceCallsMcpToolsAndSeesApplicationErrors() {
        FakeChatModel model = AgentsModel.model();
        McpBasics.Assistant assistant = McpBasics.assistant(model, McpBasics.toolProvider(List.of(client)));
        assertThat(assistant.chat("Is AERO-HELMET in stock?")).isEqualTo("The shop system says: AERO-HELMET: 14 units in stock");
        assertThat(assistant.chat("What does it cost to ship 2 kg to Norway?")).contains("22.00 EUR");
        assertThat(assistant.chat("Is SKATE-1 in stock?")).contains("Unknown SKU SKATE-1");
    }

    @Test
    void toolFilterHidesTools() {
        FakeChatModel model = AgentsModel.model();
        McpBasics.Assistant assistant = McpBasics.assistant(model, McpBasics.toolProvider(List.of(client), "stock_level"));
        // shipping_quote is filtered out, so the model has no tool to call and falls back
        assertThat(assistant.chat("What does it cost to ship 2 kg to Norway?")).isEqualTo("I do not know.");
        assertThat(model.lastRequest().toolSpecifications()).extracting(ToolSpecification::name)
                .containsExactly("stock_level");
    }

    @Test
    void mcpToolsInsideAnAgenticSequence() {
        FakeChatModel model = AgentsModel.model();
        StockChecker checker = AgenticServices.agentBuilder(StockChecker.class)
                .chatModel(model)
                .toolProvider(McpBasics.toolProvider(List.of(client)))
                .build();
        ShopAgents.ReplyWriter writer = AgenticServices.agentBuilder(ShopAgents.ReplyWriter.class)
                .chatModel(model)
                .build();
        UntypedAgent sequence = AgenticServices.sequenceBuilder().subAgents(checker, writer).outputKey("reply").build();
        assertThat(sequence.invoke(Map.of("sku", "GLOW-REAR")))
                .isEqualTo("Hi! The shop system says: GLOW-REAR: 52 units in stock Thanks for riding with Spoke & Chain.");
    }

    @Test
    void anotherClientStartsItsOwnProcessAndClosesIt() throws Exception {
        McpClient second = McpBasics.client(McpBasics.serverCommand(McpBasics.currentClasspath()));
        long before = ProcessHandle.current().children().count();
        assertThat(second.listTools()).hasSize(2);
        second.close();
        long deadline = System.currentTimeMillis() + 5_000;
        while (ProcessHandle.current().children().count() >= before && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        assertThat(ProcessHandle.current().children().count()).isLessThan(before);
    }
}
