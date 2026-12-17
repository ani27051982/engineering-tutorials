package regression;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.core.io.ClassPathResource;

import com.tutorials.springai1.advisor.AdvisorDemos;
import com.tutorials.springai1.catalog.BookCatalog;
import com.tutorials.springai1.etl.IngestionPipeline;
import com.tutorials.springai1.fake.FakeChatModel;
import com.tutorials.springai1.fake.FakeRequest;
import com.tutorials.springai1.fake.LibraryReplyRules;
import com.tutorials.springai1.fake.ReplyRule;
import com.tutorials.springai1.rag.RagService;
import com.tutorials.springai1.structured.StructuredOutputs;
import com.tutorials.springai1.tools.LibraryTools;
import com.tutorials.springai1.tools.ToolCallingService;

import support.TestModels;

/**
 * Named regression tests: each pins one behaviour that is easy to break and says so in its name.
 *
 * <p>A "recording" rule placed in front of the library rules captures every request the fake model
 * receives, so the tests can assert on what actually reached the model.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BehaviourRegressionTest {

    /** Every request the model saw, in order. */
    private final List<FakeRequest> seen = new ArrayList<>();

    private final FakeChatModel model = recordingModel();

    private FakeChatModel recordingModel() {
        List<ReplyRule> rules = new ArrayList<>();
        rules.add(request -> {
            seen.add(request);
            return Optional.empty(); // never answers; just records and lets the real rules reply
        });
        rules.addAll(new LibraryReplyRules(new BookCatalog()).all());
        return new FakeChatModel(rules, ToolCallingManager.builder().build());
    }

    @Test
    void memoryAdvisorRequiresAConversationId() {
        ChatClient client = ChatClient.builder(model)
                .defaultAdvisors(MessageChatMemoryAdvisor.builder(TestModels.memory()).build())
                .build();
        // Since 1.0 GA there is no implicit "default" conversation: forgetting the id is an error,
        // not a silent shared conversation between all users.
        assertThatThrownBy(() -> client.prompt().user("hello").call().content())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("conversationId cannot be null");
    }

    @Test
    void systemMessageStaysFirstWhenMemoryAddsHistory() {
        ChatClient client = ChatClient.builder(model)
                .defaultSystem("You are a calm librarian.")
                .defaultAdvisors(MessageChatMemoryAdvisor.builder(TestModels.memory()).build())
                .build();
        client.prompt().user("My name is Ada").advisors(a -> a.param(ChatMemory.CONVERSATION_ID, "x")).call().content();
        client.prompt().user("What is my name?").advisors(a -> a.param(ChatMemory.CONVERSATION_ID, "x")).call().content();
        List<Message> last = seen.get(seen.size() - 1).messages();
        assertThat(last.get(0).getMessageType()).isEqualTo(MessageType.SYSTEM);
        assertThat(last).extracting(Message::getMessageType)
                .containsExactly(MessageType.SYSTEM, MessageType.USER, MessageType.ASSISTANT, MessageType.USER);
    }

    @Test
    void toolContextNeverReachesTheModel() {
        ToolCallingService service = new ToolCallingService(ChatClient.builder(model), model,
                new LibraryTools(new BookCatalog()), ToolCallingManager.builder().build());
        String answer = service.ask("Reserve Dune", "M-SECRET");
        assertThat(answer).contains("M-SECRET"); // the tool saw it ...
        for (FakeRequest request : seen) {       // ... the model did not, neither in messages nor in tool schemas
            assertThat(request.messages()).noneMatch(m -> String.valueOf(m.getText()).contains("M-SECRET"));
            assertThat(request.tools()).noneMatch(t -> t.inputSchema().contains("memberId"));
        }
    }

    @Test
    void returnDirectToolSkipsTheSecondModelCall() {
        ToolCallingService service = new ToolCallingService(ChatClient.builder(model), model,
                new LibraryTools(new BookCatalog()), ToolCallingManager.builder().build());
        service.ask("Reserve Moby-Dick", "M-1");
        assertThat(seen).hasSize(1);
        service.ask("Is Moby-Dick available?", "M-1");
        assertThat(seen).hasSize(3); // tool call + follow-up
    }

    @Test
    void safeGuardBlocksBeforeTheModelIsCalled() {
        AdvisorDemos demos = new AdvisorDemos(ChatClient.builder(model));
        assertThat(demos.askGuarded("my credit card number is 4111")).isEqualTo(AdvisorDemos.BLOCKED);
        assertThat(seen).isEmpty();
    }

    @Test
    void structuredOutputFormatIsAppendedToTheUserMessage() {
        new StructuredOutputs(ChatClient.builder(model), model).recommend("a fantasy book");
        String userText = seen.get(0).userText();
        assertThat(userText).startsWith("Recommend a fantasy book").contains("JSON Schema instance");
    }

    @Test
    void defaultOptionsAreCopiedPerCall() {
        ChatOptions first = model.getDefaultOptions();
        assertThat(first).isNotSameAs(model.getDefaultOptions());
        assertThat(first.getTemperature()).isEqualTo(0.0);
        assertThat(first.getModel()).isEqualTo(FakeChatModel.MODEL_NAME);
    }

    @Test
    void ragFilterKeepsBookBlurbsOutOfPolicyAnswers() {
        SimpleVectorStore store = SimpleVectorStore.builder(TestModels.embeddingModel()).build();
        new IngestionPipeline(new ClassPathResource("docs/library-policies.txt"),
                new ClassPathResource("docs/books.json"), model).ingestInto(store);
        seen.clear(); // ingestion called the model for keywords; only the question matters here
        // "library" also occurs in The Name of the Rose blurb ("a secret library"); the filter must drop it.
        new RagService(ChatClient.builder(model), store).askPolicies("Is there a secret library?");
        // The question itself says "secret library", so look for the blurb's other words in the context.
        assertThat(seen.get(0).userText()).contains("Context information").doesNotContain("medieval abbey");
    }

    @Test
    void streamedChunksReassembleToTheCallResult() {
        String called = model.call("What is my name?");
        String streamed = String.join("", model.stream("What is my name?").collectList().block());
        assertThat(streamed).isEqualTo(called);
    }

    @Test
    void toolArgumentsAreValidJsonForTheSchema() {
        ToolCallingService service = new ToolCallingService(ChatClient.builder(model), model,
                new LibraryTools(new BookCatalog()), ToolCallingManager.builder().build());
        service.ask("Books by Shelley?", "M-1");
        // The second request ends with the tool result for exactly the argument the model sent.
        assertThat(seen.get(1).lastToolResponse()).isPresent();
        assertThat(seen.get(1).lastToolResponse().get().getResponses().get(0).responseData())
                .isEqualTo("[\"Frankenstein by Mary Shelley (1818)\"]");
    }
}
