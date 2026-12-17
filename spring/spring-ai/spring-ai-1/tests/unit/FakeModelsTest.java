package unit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.vectorstore.SimpleVectorStore;

import com.tutorials.springai1.fake.FakeChatModel;
import com.tutorials.springai1.fake.FakeEmbeddingModel;
import com.tutorials.springai1.fake.Words;
import com.tutorials.springai1.tools.LibraryTools;

import support.TestModels;

/**
 * Unit tests of the offline building blocks: the word utilities, the hash embedding model and the
 * rule-based chat model (including its 1.x-style internal tool loop).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class FakeModelsTest {

    @Test
    void wordsAreLowerCasedStemmedAndStopWordsDropped() {
        // "Books" -> "book", "days" -> "day"; "the", "is" and "of" are stop words.
        assertThat(Words.tokens("The Books of 21 Days")).containsExactly("the", "book", "of", "21", "day");
        assertThat(Words.contentWords("What is the loan period?")).containsExactly("loan", "period");
        assertThat(Words.count("  three   words here ")).isEqualTo(3);
        assertThat(Words.count(null)).isZero();
    }

    @Test
    void embeddingsAreNormalisedAndDeterministic() {
        FakeEmbeddingModel model = TestModels.embeddingModel();
        float[] a = model.embed("late fees for books");
        float[] b = TestModels.embeddingModel().embed("late fees for books");
        // Same text, new model instance: identical vector (no randomness anywhere).
        assertThat(a).containsExactly(b);
        // Unit length, so cosine similarity equals the dot product.
        assertThat(SimpleVectorStore.EmbeddingMath.norm(a)).isCloseTo(1f, org.assertj.core.data.Offset.offset(1e-5f));
        assertThat(model.dimensions()).isEqualTo(256);
    }

    @Test
    void sharedWordsMeanHigherSimilarity() {
        FakeEmbeddingModel model = TestModels.embeddingModel();
        double close = SimpleVectorStore.EmbeddingMath.cosineSimilarity(
                model.embed("loan period of a book"), model.embed("the standard loan period is 21 days"));
        double far = SimpleVectorStore.EmbeddingMath.cosineSimilarity(
                model.embed("loan period of a book"), model.embed("captain ahab hunts the white whale"));
        assertThat(close).isGreaterThan(far);
        assertThat(far).isZero();
    }

    @Test
    void emptyTextStillHasADirection() {
        // A zero vector would make cosine similarity divide by zero inside the vector store.
        float[] v = TestModels.embeddingModel().embed("the of and");
        assertThat(SimpleVectorStore.EmbeddingMath.norm(v)).isEqualTo(1f);
    }

    @Test
    void chatResponseCarriesModelNameUsageAndFinishReason() {
        ChatResponse response = TestModels.chatModel().call(new Prompt(new UserMessage("hello there")));
        assertThat(response.getResult().getOutput().getText()).startsWith("Hello! I am the library assistant.");
        assertThat(response.getMetadata().getModel()).isEqualTo(FakeChatModel.MODEL_NAME);
        // Usage = words: 2 words in, 14 words out.
        assertThat(response.getMetadata().getUsage().getPromptTokens()).isEqualTo(2);
        assertThat(response.getMetadata().getUsage().getCompletionTokens()).isEqualTo(14);
        assertThat(response.getResult().getMetadata().getFinishReason()).isEqualTo("STOP");
    }

    @Test
    void systemMessageSetsPersona() {
        String answer = TestModels.chatModel().call(
                new SystemMessage("You are a grumpy archivist."), new UserMessage("hello"));
        assertThat(answer).startsWith("[grumpy archivist] Hello!");
    }

    @Test
    void streamingEmitsWordsThatJoinToTheFullAnswer() {
        FakeChatModel model = TestModels.chatModel();
        String full = model.call("hello");
        List<String> chunks = model.stream("hello").collectList().block();
        assertThat(chunks).hasSizeGreaterThan(1);
        assertThat(String.join("", chunks)).isEqualTo(full);
    }

    @Test
    void modelRunsTheToolLoopItselfInSpringAi1() {
        FakeChatModel model = TestModels.chatModel();
        ToolCallingChatOptions options = ToolCallingChatOptions.builder()
                .toolCallbacks(ToolCallbacks.from(new LibraryTools(TestModels.catalog())))
                .build();
        ChatResponse response = model.call(new Prompt(List.of(new UserMessage("Is Dune available?")), options));
        assertThat(response.getResult().getOutput().getText())
                .isEqualTo("Here is what the library system says: Dune: 3 of 4 copies available");
        // Two generations: the tool-call request, then the final answer after the tool ran.
        assertThat(model.callCount()).isEqualTo(2);
    }

    @Test
    void disablingInternalToolExecutionReturnsTheToolCall() {
        FakeChatModel model = TestModels.chatModel();
        ToolCallingChatOptions options = ToolCallingChatOptions.builder()
                .toolCallbacks(ToolCallbacks.from(new LibraryTools(TestModels.catalog())))
                .internalToolExecutionEnabled(false)
                .build();
        ChatResponse response = model.call(new Prompt(List.of(new UserMessage("Is Dune available?")), options));
        assertThat(response.hasToolCalls()).isTrue();
        assertThat(response.getResult().getOutput().getToolCalls().get(0).arguments()).isEqualTo("{\"title\":\"Dune\"}");
        assertThat(response.getResult().getMetadata().getFinishReason()).isEqualTo("TOOL_CALLS");
        assertThat(model.callCount()).isEqualTo(1);
    }
}
