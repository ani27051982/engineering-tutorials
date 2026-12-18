package unit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.tutorials.langchain4j.fakes.FakeChatModel;
import com.tutorials.langchain4j.fakes.Requests;
import com.tutorials.langchain4j.lesson02_aiservices.AiServicesBasics;
import com.tutorials.langchain4j.lesson02_aiservices.ShopAssistant;

import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.Result;

/**
 * Lesson 02 (02-ai-services): annotations, templates and return types of AI services.
 *
 * <p>Author: Animesh Kumar Dubey
 */
@Tag("unit")
class AiServicesTest {

    private final FakeChatModel model = AiServicesBasics.model();
    private final ShopAssistant assistant = AiServicesBasics.shopAssistant(model);

    @Test
    void plainServiceSendsTheArgumentAsUserMessage() {
        assertThat(AiServicesBasics.plainAssistant(model).chat("hello")).isEqualTo("Hello! How can I help?");
        assertThat(model.lastRequest().messages()).hasSize(1);
    }

    @Test
    void systemMessageFromResourceIsRenderedWithVariables() {
        assistant.answer("Spoke & Chain", "When are you open?");
        assertThat(Requests.systemText(model.lastRequest()))
                .startsWith("You are the support assistant of Spoke & Chain, a bicycle shop.")
                .doesNotContain("{{shop}}");
    }

    @Test
    void userTemplateFillsNamedVariables() {
        assertThat(assistant.translate("good morning", "French")).isEqualTo("Bonjour");
        assertThat(Requests.lastUserText(model.lastRequest())).isEqualTo("Translate to French: good morning");
    }

    @Test
    void singleParameterIsAvailableAsIt() {
        assistant.summarize("The rear derailleur needs a new cable and fresh grease");
        assertThat(Requests.lastUserText(model.lastRequest()))
                .isEqualTo("Summarize in at most 5 words: The rear derailleur needs a new cable and fresh grease");
    }

    @Test
    void parameterNamesWorkBecauseOfTheParametersCompilerFlag() {
        assertThat(assistant.reverse("chain")).isEqualTo("niahc");
    }

    @Test
    void resultExposesMetadata() {
        Result<String> result = assistant.answerWithMetadata("Do you repair e-bikes?");
        assertThat(result.content()).isNotBlank();
        assertThat(result.tokenUsage().totalTokenCount()).isPositive();
        assertThat(result.finishReason()).isNotNull();
    }

    @Test
    void tokenStreamStreamsTheSameAnswerAsTheBlockingCall() throws Exception {
        String blocking = assistant.answerWithMetadata("When are you open?").content();
        List<String> partials = new ArrayList<>();
        CompletableFuture<ChatResponse> done = new CompletableFuture<>();
        assistant.stream("When are you open?")
                .onPartialResponse(partials::add)
                .onCompleteResponse(done::complete)
                .onError(done::completeExceptionally)
                .start();
        assertThat(done.get(5, TimeUnit.SECONDS).aiMessage().text()).isEqualTo(blocking);
        assertThat(String.join("", partials)).isEqualTo(blocking);
    }
}
