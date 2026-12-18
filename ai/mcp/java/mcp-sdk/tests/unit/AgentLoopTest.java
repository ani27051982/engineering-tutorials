package unit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.tutorials.mcp.catalogue.BookCatalogue;
import com.tutorials.mcp.fakes.FakeLibrarianModel;
import com.tutorials.mcp.lesson06_mcpwithagent.AgentLoop;
import com.tutorials.mcp.lesson06_mcpwithagent.AgentModel;
import com.tutorials.mcp.lesson06_mcpwithagent.McpToolBridge;

import support.Fixtures;

/**
 * Lesson 06: the agent loop's control flow with a scripted model and in-memory MCP.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class AgentLoopTest {

    @Test
    void bridgeExposesMcpToolsWithTheirSchemasAndHints() {
        try (Fixtures.Pair p = Fixtures.catalogue(new BookCatalogue())) {
            var specs = new McpToolBridge(p.client()).specs();
            assertThat(specs).extracting(AgentModel.ToolSpec::name).containsExactly("search_books", "reserve_book");
            assertThat(specs.get(0).readOnly()).isTrue();
            assertThat(specs.get(1).parameters()).containsKey("properties");
        }
    }

    @Test
    void searchThenReserveEndsWithAnAnswer() {
        BookCatalogue catalogue = new BookCatalogue();
        try (Fixtures.Pair p = Fixtures.catalogue(catalogue)) {
            AgentLoop.Result r = new AgentLoop(new FakeLibrarianModel(), new McpToolBridge(p.client()), 5,
                    (s, c) -> true).run("Reserve \"Hyperion\" for M-7");
            assertThat(r.stopped()).isFalse();
            assertThat(r.toolCalls()).isEqualTo(2);
            assertThat(r.answer()).startsWith("Done.");
            assertThat(catalogue.find("B006")).get().extracting(b -> b.available()).isEqualTo(false);
        }
    }

    @Test
    void approvalPolicyBlocksWritesAndTheToolNeverRuns() {
        BookCatalogue catalogue = new BookCatalogue();
        try (Fixtures.Pair p = Fixtures.catalogue(catalogue)) {
            AgentLoop.Result r = new AgentLoop(new FakeLibrarianModel(), new McpToolBridge(p.client()), 5,
                    AgentLoop.readOnlyOnly()).run("Reserve \"Hyperion\" for M-7");
            assertThat(r.trace()).anyMatch(t -> t.contains("ERROR: the user did not approve reserve_book"));
            assertThat(r.toolCalls()).isEqualTo(1);
            assertThat(catalogue.find("B006")).get().extracting(b -> b.available()).isEqualTo(true);
        }
    }

    @Test
    void hallucinatedToolsAndBadArgumentsComeBackAsObservations() {
        AtomicInteger step = new AtomicInteger();
        AgentModel confused = (conversation, tools) -> switch (step.getAndIncrement()) {
            case 0 -> new AgentModel.ToolCall("1", "delete_catalogue", Map.of());
            case 1 -> new AgentModel.ToolCall("2", "reserve_book", Map.of("book_id", "nope"));
            default -> new AgentModel.FinalAnswer(conversation.get(conversation.size() - 1).content());
        };
        try (Fixtures.Pair p = Fixtures.catalogue(new BookCatalogue())) {
            AgentLoop.Result r = new AgentLoop(confused, new McpToolBridge(p.client()), 5, (s, c) -> true)
                    .run("do things");
            assertThat(r.trace().get(0)).contains("ERROR: there is no tool named delete_catalogue");
            assertThat(r.trace().get(1)).contains("ERROR: ").contains("input validation failed");
            assertThat(r.stopped()).isFalse();
        }
    }

    @Test
    void stepBudgetStopsARunawayModel() {
        AgentModel looping = (conversation, tools) -> new AgentModel.ToolCall("x", "search_books",
                Map.of("query", "dune"));
        try (Fixtures.Pair p = Fixtures.catalogue(new BookCatalogue())) {
            AgentLoop.Result r = new AgentLoop(looping, new McpToolBridge(p.client()), 3, (s, c) -> true).run("go");
            assertThat(r.stopped()).isTrue();
            assertThat(r.toolCalls()).isEqualTo(3);
            assertThat(r.trace()).last().isEqualTo("stopped: step budget of 3 exhausted");
        }
    }
}
