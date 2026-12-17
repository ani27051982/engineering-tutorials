package integration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import com.tutorials.springai2.LibraryAssistantApplication;
import com.tutorials.springai2.fake.FakeChatModel;
import com.tutorials.springai2.fake.FakeEmbeddingModel;
import com.tutorials.springai2.tools.ToolCallingService;

/**
 * Integration test of the Spring wiring: Spring AI's auto-configuration plus the app's beans, in a
 * real application context (no web server needed for these checks).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
// classes=...: tests live in package "integration", outside the app package, so Boot cannot find
// the @SpringBootConfiguration by searching upwards; name it explicitly.
@SpringBootTest(classes = LibraryAssistantApplication.class)
class ApplicationWiringIntegrationTest {

    @Autowired
    private ApplicationContext context;

    @Autowired
    private ChatModel chatModel;

    @Autowired
    private EmbeddingModel embeddingModel;

    @Autowired
    private VectorStore vectorStore;

    @Test
    void offlineProfileProvidesTheFakeModels() {
        // spring.profiles.default=offline: no provider starter, no key, still a working app.
        assertThat(context.getEnvironment().getActiveProfiles()).isEmpty();
        assertThat(context.getEnvironment().getDefaultProfiles()).containsExactly("offline");
        assertThat(chatModel).isInstanceOf(FakeChatModel.class);
        assertThat(embeddingModel).isInstanceOf(FakeEmbeddingModel.class);
    }

    @Test
    void springAiAutoConfigurationContributesItsBeans() {
        // From spring-ai-autoconfigure-model-chat-client / -session / -tool.
        assertThat(context.getBean(ChatClient.Builder.class)).isNotNull();
        // Session memory (2.1) replaces ChatMemory; the chat-memory auto-configuration is not on
        // the classpath any more, so there is no ChatMemory bean at all.
        assertThat(context.getBean(SessionService.class)).isInstanceOf(DefaultSessionService.class);
        assertThat(context.getBeanNamesForType(
                org.springframework.ai.chat.memory.ChatMemory.class)).isEmpty();
        assertThat(context.getBean(ToolCallingManager.class)).isNotNull();
        // ChatClient.Builder is prototype-scoped: every injection point gets its own builder.
        assertThat(context.getBean(ChatClient.Builder.class)).isNotSameAs(context.getBean(ChatClient.Builder.class));
    }

    @Test
    void knowledgeBaseIsLoadedAtStartup() {
        var hits = vectorStore.similaritySearch(SearchRequest.builder().query("how much do late returns cost").topK(1).build());
        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).getText()).contains("0.25 euros per day");
    }

    @Test
    void toolsRunThroughTheAutoConfiguredManager() {
        String answer = context.getBean(ToolCallingService.class).ask("How many copies of Frankenstein are there?", "M-9");
        assertThat(answer).isEqualTo("Here is what the library system says: Frankenstein: 1 of 2 copies available");
    }
}
