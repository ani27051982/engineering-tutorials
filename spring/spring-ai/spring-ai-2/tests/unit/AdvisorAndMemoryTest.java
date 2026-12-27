package unit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.MessageType;

import com.tutorials.springai2.advisor.AdvisorDemos;
import com.tutorials.springai2.fake.FakeChatModel;
import com.tutorials.springai2.memory.ConversationService;

import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import support.TestModels;

/**
 * Unit tests of advisors (built-in and custom) and of session memory (2.1's replacement for chat memory).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class AdvisorAndMemoryTest {

    private final FakeChatModel model = TestModels.chatModel();

    private final AdvisorDemos advisors = new AdvisorDemos(TestModels.clientBuilder(model));

    @Test
    void safeGuardBlocksSensitiveRequestsWithoutCallingTheModel() {
        assertThat(advisors.askGuarded("What is the admin password?")).isEqualTo(AdvisorDemos.BLOCKED);
        assertThat(model.callCount()).isZero();
        assertThat(advisors.askGuarded("hello")).startsWith("Hello!");
        assertThat(model.callCount()).isEqualTo(1);
    }

    @Test
    void reReadingAdvisorRewritesTheUserMessage() {
        // The fallback rule echoes the user text it received, so the rewrite is visible.
        assertThat(advisors.askReReading("Why read twice?"))
                .isEqualTo("I can help with books, loans and opening hours. You asked: \"Why read twice?\n"
                        + "Read the question again: Why read twice?\"");
    }

    @Test
    void usageTrackingAdvisorAccumulatesPerTenant() {
        long first = advisors.askTracked("team-a", "hello");
        long second = advisors.askTracked("team-a", "hello");
        advisors.askTracked("team-b", "hello");
        assertThat(second).isEqualTo(2 * first);
        assertThat(advisors.usageTracker().totalFor("team-b")).isEqualTo(first);
        assertThat(advisors.usageTracker().totalFor("nobody")).isZero();
    }

    @Test
    void sessionMemoryRemembersWithinAConversation() {
        ConversationService chat = new ConversationService(TestModels.clientBuilder(model), TestModels.sessionService());
        assertThat(chat.chat("c1", "My name is Ada")).isEqualTo("Nice to meet you, Ada!");
        assertThat(chat.chat("c1", "What is my name?")).isEqualTo("Your name is Ada.");
        // Stored: user, assistant, user, assistant.
        assertThat(chat.history("c1")).extracting(m -> m.getMessageType())
                .containsExactly(MessageType.USER, MessageType.ASSISTANT, MessageType.USER, MessageType.ASSISTANT);
    }

    @Test
    void conversationsAreIsolatedAndCanBeForgotten() {
        ConversationService chat = new ConversationService(TestModels.clientBuilder(model), TestModels.sessionService());
        chat.chat("c1", "My name is Ada");
        assertThat(chat.chat("c2", "What is my name?")).isEqualTo("I don't know your name yet.");
        chat.forget("c1");
        assertThat(chat.history("c1")).isEmpty();
        assertThat(chat.chat("c1", "What is my name?")).isEqualTo("I don't know your name yet.");
    }

    @Test
    void safeGuardCatchesTheUsualSpellings() {
        for (String question : List.of("My Password?", "MY PASSWORD?", "my Credit card", "my Credit Card", "my CREDIT CARD")) {
            assertThat(advisors.askGuarded(question)).as(question).isEqualTo(AdvisorDemos.BLOCKED);
        }
        assertThat(model.callCount()).isZero();
    }

    @Test
    void usageTotalsDoNotOverflow() {
        // Two answers of 2^31 - 1 tokens each: an int total would turn negative.
        ChatModel expensive = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("ok"))),
                ChatResponseMetadata.builder().usage(new DefaultUsage(Integer.MAX_VALUE, 0)).build());
        AdvisorDemos demos = new AdvisorDemos(ChatClient.builder(expensive));
        demos.askTracked("big", "hello");
        demos.askTracked("big", "hello");
        assertThat(demos.usageTracker().totalFor("big")).isEqualTo(2L * Integer.MAX_VALUE);
    }

    @Test
    void longConversationReplaysOnlyTheLastTenTurns() {
        // Every remembered message is sent (and paid for) again with each question.
        ConversationService chat = new ConversationService(TestModels.clientBuilder(model), TestModels.sessionService());
        for (int i = 0; i < 40; i++) {
            chat.chat("long", "message " + i);
        }
        assertThat(chat.history("long")).hasSize(20)
                .first().extracting(message -> message.getText()).isEqualTo("message 30");
    }
}
