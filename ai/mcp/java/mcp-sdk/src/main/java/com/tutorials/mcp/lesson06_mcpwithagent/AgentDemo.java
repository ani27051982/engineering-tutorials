package com.tutorials.mcp.lesson06_mcpwithagent;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.tutorials.mcp.catalogue.BookCatalogue;
import com.tutorials.mcp.fakes.FakeLibrarianModel;
import com.tutorials.mcp.lesson02_client.ClientDemo;
import com.tutorials.mcp.support.InMemoryTransport;
import com.tutorials.mcp.support.Quiet;

/**
 * Lesson 06 entry point: an agent that uses the catalogue's tools through MCP.
 *
 * @author Animesh Kumar Dubey
 */
public final class AgentDemo {

    private AgentDemo() {
    }

    /** The tasks the demo runs, in order, against one shared catalogue. */
    public static final List<String> TASKS = List.of(
            "Find books by Gibson",
            "Please reserve \"The Hobbit\" for M-3",
            "Reserve \"Foundation\" for M-3",
            "Reserve \"The Hobbit\" for M-4");

    /**
     * Runs {@link #TASKS} with writes approved, then one task under the read-only policy and one with
     * a model that never stops.
     *
     * @return output lines
     */
    public static List<String> run() {
        List<String> out = new ArrayList<>();
        try (ClientDemo.Connected c = ClientDemo.connect(new InMemoryTransport(), new BookCatalogue())) {
            McpToolBridge bridge = new McpToolBridge(c.client());
            out.add("tools given to the model: " + bridge.specs().stream()
                    .map(s -> s.name() + (s.readOnly() ? " (read-only)" : " (writes)")).toList());

            AgentLoop agent = new AgentLoop(new FakeLibrarianModel(), bridge, 5, (spec, call) -> true);
            for (String task : TASKS) {
                AgentLoop.Result r = agent.run(task);
                out.add("user: " + task);
                r.trace().forEach(t -> out.add("  " + t));
            }

            out.add("-- same request, read-only policy (writes need a human)");
            AgentLoop cautious = new AgentLoop(new FakeLibrarianModel(), bridge, 5, AgentLoop.readOnlyOnly());
            cautious.run("Reserve \"Neuromancer\" for M-5").trace().forEach(t -> out.add("  " + t));

            out.add("-- a model that never stops calling tools");
            AgentModel looping = (conversation, tools) -> new AgentModel.ToolCall("loop", "search_books",
                    Map.of("query", "dune"));
            AgentLoop.Result runaway = new AgentLoop(looping, bridge, 3, (spec, call) -> true).run("Find dune");
            out.add("  stopped=" + runaway.stopped() + " toolCalls=" + runaway.toolCalls() + ": " + runaway.answer());
        }
        return out;
    }

    /**
     * Prints the demo.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        Quiet.logging();
        System.out.println("Lesson 06: an agent loop over MCP tools (deterministic stand-in model)");
        run().forEach(System.out::println);
    }
}
