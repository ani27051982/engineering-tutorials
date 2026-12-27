package regression;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.core.io.ClassPathResource;

import com.tutorials.springai2.advisor.AdvisorDemos;
import com.tutorials.springai2.catalog.BookCatalog;
import com.tutorials.springai2.etl.IngestionPipeline;
import com.tutorials.springai2.fake.FakeChatModel;
import com.tutorials.springai2.fake.FakeRequest;
import com.tutorials.springai2.fake.LibraryReplyRules;
import com.tutorials.springai2.fake.ReplyRule;
import com.tutorials.springai2.rag.RagService;
import com.tutorials.springai2.structured.StructuredOutputs;
import com.tutorials.springai2.tools.LibraryTools;
import com.tutorials.springai2.tools.ToolCallingService;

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
    void sessionAdvisorsRequireASessionId() {
        ChatClient client = ChatClient.builder(model)
                .defaultAdvisors(SessionAdvisors.builder(TestModels.sessionService()).build())
                .build();
        // As with 1.x chat memory, there is no implicit "default" conversation: forgetting the id
        // is an error, never a silent conversation shared between all users.
        assertThatThrownBy(() -> client.prompt().user("hello").call().content())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("No session ID found");
    }

    @Test
    void systemMessageStaysFirstWhenSessionMemoryAddsHistory() {
        ChatClient client = ChatClient.builder(model)
                .defaultSystem("You are a calm librarian.")
                .defaultAdvisors(SessionAdvisors.builder(TestModels.sessionService()).build())
                .build();
        client.prompt().user("My name is Ada").advisors(SessionAdvisors.session("x")).call().content();
        client.prompt().user("What is my name?").advisors(SessionAdvisors.session("x")).call().content();
        List<Message> last = seen.get(seen.size() - 1).messages();
        assertThat(last.get(0).getMessageType()).isEqualTo(MessageType.SYSTEM);
        assertThat(last).extracting(Message::getMessageType)
                .containsExactly(MessageType.SYSTEM, MessageType.USER, MessageType.ASSISTANT, MessageType.USER);
    }

    @Test
    void sessionMemoryKeepsToolCallsAndToolResults() {
        // Unlike 1.x ChatMemory (user + assistant text only), a session records the whole turn,
        // tool call and tool result included, so the next prompt still "knows" what the tool said.
        var sessions = TestModels.sessionService();
        ChatClient client = ChatClient.builder(model)
                .defaultAdvisors(SessionAdvisors.builder(sessions).build())
                .build();
        client.prompt().user("Is Dune available?").tools(new LibraryTools(new BookCatalog()))
                .advisors(SessionAdvisors.session("t")).call().content();
        assertThat(sessions.getActiveMessages("t")).extracting(Message::getMessageType)
                .containsExactly(MessageType.USER, MessageType.ASSISTANT, MessageType.TOOL, MessageType.ASSISTANT);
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
    void optionsAreImmutableAndChangedOnlyThroughMutate() {
        // 2.x: no setters, no copy(); getOptions() can hand out the same instance safely.
        ChatOptions options = model.getOptions();
        assertThat(options).isSameAs(model.getOptions());
        ChatOptions warmer = options.mutate().temperature(0.7).build();
        assertThat(warmer.getTemperature()).isEqualTo(0.7);
        assertThat(warmer.getModel()).isEqualTo(FakeChatModel.MODEL_NAME); // mutate() keeps the rest
        assertThat(options.getTemperature()).isEqualTo(0.0);              // the original is untouched
    }

    @Test
    void toolCallingAdvisorCanBeSwitchedOffPerRequest() {
        ToolCallingService service = new ToolCallingService(ChatClient.builder(model), model,
                new LibraryTools(new BookCatalog()), ToolCallingManager.builder().build());
        var calls = service.toolCallsOnly("Is Dune available?");
        assertThat(calls).extracting(c -> c.name()).containsExactly("checkAvailability");
        assertThat(seen).hasSize(1); // no second round: nothing ran the tool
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

    @Test
    void ownToolCallingAdvisorReplacesTheAutomaticOne() {
        // A ToolAdvisor in the chain switches auto-registration off: still one loop, two model calls.
        ChatClient client = ChatClient.builder(model)
                .defaultAdvisors(ToolCallingAdvisor.builder().toolCallingManager(ToolCallingManager.builder().build()).build())
                .build();
        client.prompt().user("Is Dune available?").tools(new LibraryTools(new BookCatalog())).call().content();
        assertThat(seen).hasSize(2);
    }

    @Test
    void expiredSessionsStayUntilSomebodyDeletesThem() {
        SessionService sessions = DefaultSessionService.builder()
                .sessionRepository(InMemorySessionRepository.builder().build())
                .defaultTimeToLive(Duration.ofMillis(1))
                .build();
        sessions.create(CreateSessionRequest.builder().id("old").build());
        sessions.appendMessage("old", new UserMessage("hello"));
        Instant later = Instant.now().plusSeconds(60);
        assertThat(sessions.getActiveMessages("old")).hasSize(1);
        assertThat(sessions.deleteExpiredSessions(later)).isEqualTo(1);
        assertThat(sessions.findById("old")).isNull();
    }
}
