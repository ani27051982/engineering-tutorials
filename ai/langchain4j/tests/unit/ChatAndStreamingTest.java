package unit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.tutorials.langchain4j.fakes.FakeChatModel;
import com.tutorials.langchain4j.fakes.FakeStreamingChatModel;
import com.tutorials.langchain4j.lesson01_chatstreaming.ChatBasics;
import com.tutorials.langchain4j.lesson01_chatstreaming.StreamingBasics;

import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;

/**
 * Lesson 01 (01-chat-and-streaming): the low-level ChatModel and StreamingChatModel APIs.
 *
 * <p>Author: Animesh Kumar Dubey
 */
@Tag("unit")
class ChatAndStreamingTest {

    private final ChatBasics.RecordingListener listener = new ChatBasics.RecordingListener();
    private final FakeChatModel model = ChatBasics.model(listener);

    @Test
    void plainChatReturnsText() {
        assertThat(ChatBasics.ask(model, "What is the capital of France?")).isEqualTo("Paris is the capital of France.");
    }

    @Test
    void systemMessageChangesTheAnswer() {
        ChatResponse response = ChatBasics.askAs(model, "You are a pirate.", "What is the capital of France?");
        assertThat(response.aiMessage().text()).startsWith("Arr, ");
        assertThat(response.finishReason()).isEqualTo(FinishReason.STOP);
    }

    @Test
    void requestParametersOverrideModelDefaultsAndKeepTheRest() {
        ChatResponse cut = ChatBasics.askWithParameters(model, "What is LangChain4j?", 6);
        assertThat(cut.finishReason()).isEqualTo(FinishReason.LENGTH);
        assertThat(cut.aiMessage().text().split(" ")).hasSize(6);
        // temperature came from the request, the model name from the model's defaults
        assertThat(model.lastRequest().temperature()).isEqualTo(0.0);
        assertThat(model.lastRequest().modelName()).isEqualTo("fake-small");
    }

    @Test
    void listenerSeesRequestAndResponse() {
        ChatBasics.ask(model, "What is the capital of France?");
        assertThat(listener.events()).hasSize(2);
        assertThat(listener.events().get(0)).startsWith("request");
        assertThat(listener.events().get(1)).startsWith("response");
    }

    @Test
    void streamingDeliversPartialsThatAddUpToTheFullAnswer() {
        StreamingBasics.StreamResult result = StreamingBasics.stream(StreamingBasics.model(), "What is LangChain4j?", 0);
        assertThat(result.partials()).hasSizeGreaterThan(5);
        assertThat(result.text()).isEqualTo(ChatBasics.LANGCHAIN4J_ANSWER.strip());
        assertThat(result.response().aiMessage().text()).isEqualTo(result.text());
        assertThat(result.cancelled()).isFalse();
    }

    @Test
    void cancellingStopsTheStreamWithoutACompleteResponse() {
        StreamingBasics.StreamResult result = StreamingBasics.stream(StreamingBasics.model(), "What is LangChain4j?", 3);
        assertThat(result.partials()).hasSize(3);
        assertThat(result.response()).isNull();
        assertThat(result.cancelled()).isTrue();
    }

    @Test
    void streamingModelRecordsItsRequests() {
        FakeStreamingChatModel streaming = StreamingBasics.model();
        StreamingBasics.stream(streaming, "What is LangChain4j?", 0);
        assertThat(streaming.requests()).hasSize(1);
    }
}
