package unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.tutorials.langchain4j.fakes.FakeChatModel;
import com.tutorials.langchain4j.lesson04_tools.ManualToolLoop;
import com.tutorials.langchain4j.lesson04_tools.ShopTools;
import com.tutorials.langchain4j.lesson04_tools.ToolsBasics;

import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.agent.tool.ToolSpecifications;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.service.Result;

/**
 * Lesson 04 (04-tools): tool specifications, the tool loop, tool errors and the round-trip limit.
 *
 * <p>Author: Animesh Kumar Dubey
 */
@Tag("unit")
class ToolsTest {

    private final ShopTools tools = new ShopTools();
    private final FakeChatModel model = ToolsBasics.model();
    private final ToolsBasics.ShopAgent agent = ToolsBasics.agent(model, tools);

    @Test
    void toolAndParameterDescriptionsBecomeTheSpecification() {
        ToolSpecification convert = ToolSpecifications.toolSpecificationsFrom(ShopTools.class).stream()
                .filter(s -> s.name().equals("convert")).findFirst().orElseThrow();
        assertThat(convert.description()).isEqualTo("Converts an amount of money from one currency to another");
        assertThat(convert.parameters().properties()).containsOnlyKeys("amount", "from", "to");
        assertThat(convert.parameters().required()).containsExactlyInAnyOrder("amount", "from", "to");
    }

    @Test
    void oneToolCallThenAnAnswer() {
        assertThat(agent.chat("Convert 100 USD to EUR")).isEqualTo("That is 92.0.");
        assertThat(tools.calls()).containsExactly("convert(100.0,USD,EUR)");
        assertThat(model.requests()).hasSize(2);
    }

    @Test
    void parallelToolCallsInOneReply() {
        String answer = agent.chat("Where are my orders A-1001 and A-1002?");
        assertThat(answer).contains("A-1001: SHIPPED").contains("A-1002: PACKING");
        assertThat(model.requests()).hasSize(2);
    }

    @Test
    void sequentialToolCallsFeedEachOther() {
        Result<String> result = agent.chatWithResult("Convert the total of order A-1001 to EUR");
        assertThat(result.content()).isEqualTo("That is 105.71.");
        assertThat(result.toolExecutions()).extracting(t -> t.request().name()).containsExactly("orderStatus", "convert");
    }

    @Test
    void defaultErrorHandlingSendsTheRawExceptionMessageToTheModel() {
        assertThat(agent.chat("Where is order Z-9999?")).contains("table shop.orders");
    }

    @Test
    void hardenedAgentSanitisesErrorsAndHandlesHallucinatedNamesAndBadArguments() {
        ToolsBasics.ShopAgent hardened = ToolsBasics.hardenedAgent(ToolsBasics.model(), new ShopTools(), 5);
        assertThat(hardened.chat("Where is order Z-9999?")).doesNotContain("shop.orders").contains("not found");
        assertThat(hardened.chat("Please teleport my bike")).contains("no tool called teleportBike");
        assertThat(hardened.chat("Status with broken arguments please")).contains("Invalid arguments");
    }

    @Test
    void roundTripLimitStopsALongToolChain() {
        ToolsBasics.ShopAgent capped = ToolsBasics.hardenedAgent(ToolsBasics.model(), new ShopTools(), 2);
        assertThatThrownBy(() -> capped.chat("Convert the total of order A-1001 to EUR"))
                .hasMessageContaining("exceeded 2 tool calling round trips");
    }

    @Test
    void immediateToolsSkipTheSecondModelCall() {
        Result<String> result = agent.chatWithResult("Please book a repair for my brakes");
        assertThat(result.content()).isNull();
        assertThat(result.toolExecutions().get(0).result()).startsWith("REPAIR-");
        assertThat(model.requests()).hasSize(1);
    }

    @Test
    void manualLoopShowsEveryMessage() {
        List<ChatMessage> transcript = ManualToolLoop.run(ToolsBasics.model(), new ShopTools(), "Convert 100 USD to GBP", 5);
        assertThat(transcript).hasSize(4);
        assertThat(transcript.get(1)).isInstanceOf(AiMessage.class);
        assertThat(((AiMessage) transcript.get(1)).hasToolExecutionRequests()).isTrue();
        assertThat(transcript.get(2)).isInstanceOf(ToolExecutionResultMessage.class);
        assertThat(((AiMessage) transcript.get(3)).text()).isEqualTo("That is 79.0.");
    }

    @Test
    void toolsAreUsableAsPlainJava() {
        assertThat(tools.convert(100, "USD", "GBP")).isEqualTo(79.0);
        assertThatThrownBy(() -> tools.convert(1, "USD", "JPY")).hasMessageContaining("JPY");
    }
}
