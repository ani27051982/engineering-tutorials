package com.tutorials.springai1.fake;

import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import com.tutorials.springai1.catalog.BookCatalog;

/**
 * Registers the fake {@code ChatModel} and {@code EmbeddingModel} beans for the "offline" profile.
 *
 * <p>This is the only place where the app chooses its models. Everything else depends on the
 * Spring AI interfaces ({@code ChatModel}, {@code ChatClient.Builder}, {@code EmbeddingModel}), so
 * swapping in OpenAI, Ollama or any other provider means: add its starter, activate another profile,
 * and these beans disappear. Spring AI's auto-configuration then builds the
 * {@code ChatClient.Builder} from whichever {@code ChatModel} bean exists.
 *
 * <p>The "offline" profile is the default (see {@code spring.profiles.default} in
 * application.yml), so the demo app and every test run without network or API keys.
 *
 * @author Animesh Kumar Dubey
 */
@Configuration(proxyBeanMethods = false)
@Profile("offline")
public class OfflineModelsConfiguration {

    /** Vector length of the fake embeddings; small enough to read, big enough for few collisions. */
    public static final int EMBEDDING_DIMENSIONS = 256;

    /**
     * The deterministic chat model.
     *
     * @param catalog            the books the "model" knows
     * @param toolCallingManager auto-configured by spring-ai-autoconfigure-model-tool; runs @Tool methods
     * @return the fake chat model
     */
    @Bean
    public FakeChatModel chatModel(BookCatalog catalog, ToolCallingManager toolCallingManager) {
        return new FakeChatModel(new LibraryReplyRules(catalog).all(), toolCallingManager);
    }

    /**
     * The deterministic embedding model used by the vector store.
     *
     * @return the fake embedding model
     */
    @Bean
    public FakeEmbeddingModel embeddingModel() {
        return new FakeEmbeddingModel(EMBEDDING_DIMENSIONS);
    }
}
