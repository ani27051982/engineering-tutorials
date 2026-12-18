package unit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.DefaultToolCallingManager;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.function.FunctionToolCallback;

import com.tutorials.springmcp.fake.FakeLibrarianChatModel;

/**
 * The stand-in model's decisions, one generation at a time (no ChatClient, no MCP).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class FakeLibrarianChatModelTest {

    private final FakeLibrarianChatModel model = new FakeLibrarianChatModel(DefaultToolCallingManager.builder().build());

    private static ToolCallback tool(String name) {
        return FunctionToolCallback.builder(name, (String in) -> "unused").inputType(String.class)
                .description(name).build();
    }

    private AssistantMessage call(List<Message> messages, ToolCallback... tools) {
        return model.call(new Prompt(messages, ToolCallingChatOptions.builder().toolCallbacks(tools).build()))
                .getResult().getOutput();
    }

    @Test
    void asksForSearchWhenTheToolIsOffered() {
        AssistantMessage first = call(List.of(new UserMessage("Find books by Gibson")), tool("search_books"));
        assertThat(first.getToolCalls()).singleElement().satisfies(c -> {
            assertThat(c.name()).isEqualTo("search_books");
            assertThat(c.arguments()).isEqualTo("{\"query\":\"Gibson\"}");
        });
    }

    @Test
    void neverCallsAToolItWasNotGiven() {
        AssistantMessage reply = call(List.of(new UserMessage("Reserve \"Dune\" for M-1")), tool("reserve_book"));
        assertThat(reply.hasToolCalls()).isFalse();
        assertThat(reply.getText()).isEqualTo("I do not have a tool for that.");
    }

    @Test
    void readsMcpContentJsonFromToolResults() {
        String mcpContent = "[{\"text\":\"B001 | Dune | Frank Herbert | 1965 | available\"}]";
        AssistantMessage reply = call(List.of(new UserMessage("Reserve \"Dune\" for M-1"),
                AssistantMessage.builder().content("").toolCalls(List.of(new AssistantMessage.ToolCall("c1",
                        "function", "search_books", "{}"))).build(),
                ToolResponseMessage.builder().responses(List.of(new ToolResponseMessage.ToolResponse("c1",
                        "search_books", mcpContent))).build()), tool("search_books"), tool("reserve_book"));
        assertThat(reply.getToolCalls()).singleElement().satisfies(c -> assertThat(c.arguments())
                .isEqualTo("{\"book_id\":\"B001\",\"member_id\":\"M-1\"}"));
    }
}
