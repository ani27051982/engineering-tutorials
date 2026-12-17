package unit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.MessageType;

import com.tutorials.springai2.advisor.AdvisorDemos;
import com.tutorials.springai2.fake.FakeChatModel;
import com.tutorials.springai2.memory.ConversationService;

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
        int first = advisors.askTracked("team-a", "hello");
        int second = advisors.askTracked("team-a", "hello");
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
}
