package com.tutorials.langchain4j.lesson08_agentsmcp;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

import com.tutorials.langchain4j.fakes.FakeChatModel;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.agentic.UntypedAgent;
import dev.langchain4j.agentic.scope.ResultWithAgenticScope;
import dev.langchain4j.agentic.supervisor.SupervisorAgent;
import dev.langchain4j.mcp.client.McpClient;

/**
 * Lesson 08 demo: a sequential workflow, a supervisor, a runaway supervisor stopped by its
 * invocation limit, and an assistant using tools from a child-process MCP server.
 * Run with target/test-classes on the classpath so the MCP server class can be found.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class AgentsAndMcpDemo {

    private AgentsAndMcpDemo() {
    }

    public static void main(String[] args) throws Exception {
        System.out.println("== 08-agents-and-mcp ==");
        FakeChatModel model = AgentsModel.model();

        UntypedAgent pipeline = Workflows.blurbPipeline(model);
        System.out.println("sequence:   " + pipeline.invoke(Map.of("product", "Aero Helmet")));

        SupervisorAgent supervisor = Workflows.supportSupervisor(model, model, 10);
        ResultWithAgenticScope<String> result =
                supervisor.invokeWithAgenticScope("Where is my order A-1001 and what is its total in EUR?");
        System.out.println("supervisor: " + result.result());
        result.agenticScope().agentInvocations().forEach(
                call -> System.out.println("   ran " + call.agentName() + " -> " + call.output()));

        SupervisorAgent runaway = Workflows.supportSupervisor(AgentsModel.runawayPlanner(), model, 3);
        ResultWithAgenticScope<String> stopped = runaway.invokeWithAgenticScope("Where is my order A-1002?");
        System.out.println("runaway:    " + stopped.result() + " (after "
                + stopped.agenticScope().agentInvocations().size() + " invocations, cap 3)");

        if (!McpBasics.serverAvailable()) {
            System.out.println("mcp:        skipped, add target/test-classes to the classpath");
            return;
        }
        try (McpClient client = McpBasics.client(McpBasics.serverCommand(McpBasics.currentClasspath()))) {
            List<String> tools = client.listTools().stream()
                    .map(ToolSpecification::name).sorted(Comparator.naturalOrder()).toList();
            System.out.println("mcp tools:  " + tools);
            String direct = client.executeTool(ToolExecutionRequest.builder()
                    .id("direct-1").name("stock_level").arguments("{\"sku\":\"GLOW-REAR\"}").build()).resultText();
            System.out.println("direct:     " + direct);
            McpBasics.Assistant assistant = McpBasics.assistant(model, McpBasics.toolProvider(List.of(client)));
            System.out.println("assistant:  " + assistant.chat("Is AERO-HELMET in stock?"));
            System.out.println("assistant:  " + assistant.chat("What does it cost to ship 2 kg to Norway?"));
            System.out.println("assistant:  " + assistant.chat("Is SKATE-1 in stock?"));
        }
    }
}
