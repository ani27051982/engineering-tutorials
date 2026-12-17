package support;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.model.tool.ToolCallingManager;

import com.tutorials.springai1.catalog.BookCatalog;
import com.tutorials.springai1.fake.FakeChatModel;
import com.tutorials.springai1.fake.FakeEmbeddingModel;
import com.tutorials.springai1.fake.LibraryReplyRules;
import com.tutorials.springai1.fake.OfflineModelsConfiguration;

/**
 * Builds the offline models without a Spring context, for fast unit tests.
 *
 * <p>Spring AI's building blocks are plain objects: {@code ChatClient.builder(model)} works without
 * Spring, and {@code ToolCallingManager.builder().build()} is the same manager Boot would
 * auto-configure. Each call returns fresh instances, so tests never share state.
 *
 * @author Animesh Kumar Dubey
 */
public final class TestModels {

    private TestModels() {
    }

    /**
     * A fresh catalogue.
     *
     * @return the book catalogue
     */
    public static BookCatalog catalog() {
        return new BookCatalog();
    }

    /**
     * A fresh fake chat model with the library rules and a default tool calling manager.
     *
     * @return the chat model
     */
    public static FakeChatModel chatModel() {
        return new FakeChatModel(new LibraryReplyRules(catalog()).all(), ToolCallingManager.builder().build());
    }

    /**
     * A fresh fake embedding model with the app's dimensions.
     *
     * @return the embedding model
     */
    public static FakeEmbeddingModel embeddingModel() {
        return new FakeEmbeddingModel(OfflineModelsConfiguration.EMBEDDING_DIMENSIONS);
    }

    /**
     * A ChatClient builder over the given model, as Boot's auto-configuration would create it.
     *
     * @param model the chat model
     * @return a new builder
     */
    public static ChatClient.Builder clientBuilder(FakeChatModel model) {
        return ChatClient.builder(model);
    }

    /**
     * An in-memory chat memory keeping the last 20 messages.
     *
     * @return the chat memory
     */
    public static ChatMemory memory() {
        return MessageWindowChatMemory.builder().build();
    }
}
