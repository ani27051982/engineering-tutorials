package unit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.tutorials.langchain4j.fakes.FakeChatModel;
import com.tutorials.langchain4j.fakes.Requests;
import com.tutorials.langchain4j.lesson08_agentsmcp.AgentsModel;
import com.tutorials.langchain4j.lesson08_agentsmcp.Workflows;

import dev.langchain4j.agentic.scope.AgentInvocation;
import dev.langchain4j.agentic.scope.ResultWithAgenticScope;

/**
 * Lesson 08 (08-agents-and-mcp), agent half: sequential and supervisor workflows.
 *
 * <p>Author: Animesh Kumar Dubey
 */
@Tag("unit")
class AgentsTest {

    private final FakeChatModel model = AgentsModel.model();

    @Test
    void sequenceRunsJavaAndAiAgentsInOrderThroughTheScope() {
        Object result = Workflows.blurbPipeline(model).invoke(Map.of("product", "Aero Helmet"));
        assertThat(result).isEqualTo("The Aero Helmet, only 89.90 EUR!");
        // the writer received the price the Java agent wrote into the scope
        assertThat(Requests.lastUserText(model.requests().get(0)))
                .isEqualTo("Write a one sentence blurb for Aero Helmet that costs 89.90 EUR.");
        assertThat(model.requests()).hasSize(2);
    }

    @Test
    void supervisorPlansLooksUpConvertsAndReplies() {
        ResultWithAgenticScope<String> result = Workflows.supportSupervisor(model, model, 10)
                .invokeWithAgenticScope("Where is my order A-1001 and what is its total in EUR?");
        assertThat(result.result()).startsWith("Hi! Order A-1001 is SHIPPED").contains("105.71 EUR");
        assertThat(result.agenticScope().agentInvocations()).extracting(AgentInvocation::agentName)
                .containsExactly("orderLookup", "currencyConverter", "replyWriter");
        assertThat(result.agenticScope().readState("orderId")).isEqualTo("A-1001");
    }

    @Test
    void supervisorSkipsStepsTheRequestDoesNotNeed() {
        ResultWithAgenticScope<String> result = Workflows.supportSupervisor(model, model, 10)
                .invokeWithAgenticScope("Where is my order A-1002?");
        assertThat(result.agenticScope().agentInvocations()).extracting(AgentInvocation::agentName)
                .containsExactly("orderLookup", "replyWriter");
    }

    @Test
    void plannerSeesEveryAgentCardInItsSystemPrompt() {
        Workflows.supportSupervisor(model, model, 10).invoke("Where is my order A-1002?");
        String system = Requests.systemText(model.requests().get(0));
        assertThat(system).contains("'orderLookup", "'currencyConverter", "'replyWriter")
                .contains("Looks up the status and total of an order by its id");
    }

    @Test
    void maxAgentsInvocationsStopsARunawayPlanner() {
        ResultWithAgenticScope<String> result = Workflows.supportSupervisor(AgentsModel.runawayPlanner(), model, 3)
                .invokeWithAgenticScope("Where is my order A-1002?");
        List<AgentInvocation> calls = result.agenticScope().agentInvocations();
        assertThat(calls).hasSize(3).allMatch(c -> c.agentName().equals("orderLookup"));
        // no error: the supervisor quietly returns the last response it had
        assertThat(result.result()).isEqualTo("Order A-1002 is PACKING, total 42.00 USD.");
    }
}
