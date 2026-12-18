package unit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.tutorials.langchain4j.fakes.FakeChatModel;
import com.tutorials.langchain4j.lesson05_chatmemory.ChatMemoryBasics;
import com.tutorials.langchain4j.lesson05_chatmemory.MapChatMemoryStore;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;

/**
 * Lesson 05 (05-chat-memory): windows, per-user memory and persistent stores.
 *
 * <p>Author: Animesh Kumar Dubey
 */
@Tag("unit")
class ChatMemoryTest {

    private final FakeChatModel model = ChatMemoryBasics.model();

    @Test
    void roomyWindowRemembers() {
        ChatMemory memory = ChatMemoryBasics.window(10);
        ChatMemoryBasics.Assistant assistant = ChatMemoryBasics.assistant(model, memory);
        assistant.chat("Hi, my name is Ana");
        assertThat(assistant.chat("What is my name?")).isEqualTo("Your name is Ana.");
        assertThat(memory.messages()).hasSize(5);
    }

    @Test
    void smallWindowForgetsButKeepsTheSystemMessage() {
        ChatMemory memory = ChatMemoryBasics.window(3);
        ChatMemoryBasics.Assistant assistant = ChatMemoryBasics.assistant(model, memory);
        assistant.chat("Hi, my name is Ana");
        assistant.chat("I ride a gravel bike");
        assertThat(assistant.chat("What is my name?")).isEqualTo("I do not know your name yet.");
        assertThat(memory.messages()).hasSize(3);
        assertThat(memory.messages().get(0)).isInstanceOf(SystemMessage.class);
    }

    @Test
    void tokenWindowEvictsByTokens() {
        ChatMemory memory = ChatMemoryBasics.tokenWindow(40);
        ChatMemoryBasics.Assistant assistant = ChatMemoryBasics.assistant(model, memory);
        assistant.chat("Hi, my name is Ana");
        assistant.chat("I ride a gravel bike with wide tyres and I like long rides on weekends");
        assertThat(assistant.chat("What is my name?")).isEqualTo("I do not know your name yet.");
    }

    @Test
    void memoryIdSeparatesUsers() {
        ChatMemoryBasics.MultiUserAssistant multi =
                ChatMemoryBasics.multiUser(model, ChatMemoryBasics.provider(new MapChatMemoryStore(), 20));
        multi.chat("ana", "My name is Ana");
        multi.chat("ben", "My name is Ben");
        assertThat(multi.chat("ana", "What is my name?")).isEqualTo("Your name is Ana.");
        assertThat(multi.chat("ben", "What is my name?")).isEqualTo("Your name is Ben.");
    }

    @Test
    void theStoreIsTheMemoryAcrossServiceInstances() {
        MapChatMemoryStore store = new MapChatMemoryStore();
        ChatMemoryBasics.multiUser(model, ChatMemoryBasics.provider(store, 20)).chat("ana", "My name is Ana");
        ChatMemoryBasics.MultiUserAssistant restarted = ChatMemoryBasics.multiUser(model, ChatMemoryBasics.provider(store, 20));
        assertThat(restarted.chat("ana", "What is my name?")).isEqualTo("Your name is Ana.");
        assertThat(store.rawJson("ana")).startsWith("[{");
    }

    @Test
    void evictingAToolCallAlsoEvictsItsOrphanedResults() {
        ChatMemory memory = MessageWindowChatMemory.withMaxMessages(2);
        ToolExecutionRequest call = ToolExecutionRequest.builder().id("1").name("orderStatus").arguments("{}").build();
        memory.add(UserMessage.from("status?"));
        memory.add(AiMessage.from(call));
        memory.add(ToolExecutionResultMessage.from(call, "SHIPPED"));
        memory.add(AiMessage.from("It shipped."));
        List<ChatMessage> kept = memory.messages();
        // A ToolExecutionResultMessage without its AiMessage is invalid for most providers.
        // Window 2 evicts the tool call; its result would be orphaned, so it goes too (window is now 1).
        assertThat(kept).noneMatch(m -> m instanceof ToolExecutionResultMessage);
        assertThat(kept).containsExactly(AiMessage.from("It shipped."));
    }
}
