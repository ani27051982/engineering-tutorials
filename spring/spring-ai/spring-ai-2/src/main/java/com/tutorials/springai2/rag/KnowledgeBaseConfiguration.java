package com.tutorials.springai2.rag;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.tutorials.springai2.etl.IngestionPipeline;

/**
 * The vector store and its start-up loading.
 *
 * <p>{@link SimpleVectorStore} keeps vectors in a map and searches by brute force: perfect for
 * tutorials, tests and small data sets (it can also save to and load from a JSON file). Production
 * apps swap in PGVector, Redis, Elasticsearch, ... by changing this one bean; the advisors only see
 * the {@link VectorStore} interface.
 *
 * @author Animesh Kumar Dubey
 */
@Configuration(proxyBeanMethods = false)
public class KnowledgeBaseConfiguration {

    /**
     * The in-memory vector store.
     *
     * @param embeddingModel turns documents and queries into vectors
     * @return the vector store
     */
    @Bean
    public SimpleVectorStore vectorStore(EmbeddingModel embeddingModel) {
        return SimpleVectorStore.builder(embeddingModel).build();
    }

    /**
     * Loads the library documents once the context is ready.
     *
     * @param pipeline    the ETL pipeline
     * @param vectorStore where to load them
     * @return a runner Spring Boot calls after start-up
     */
    @Bean
    public ApplicationRunner loadKnowledgeBase(IngestionPipeline pipeline, VectorStore vectorStore) {
        return args -> pipeline.ingestInto(vectorStore);
    }
}
