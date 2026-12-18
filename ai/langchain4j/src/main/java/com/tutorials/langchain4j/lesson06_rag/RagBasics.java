package com.tutorials.langchain4j.lesson06_rag;

import java.util.Comparator;
import java.util.List;

import com.tutorials.langchain4j.fakes.FakeEmbeddingModel;
import com.tutorials.langchain4j.support.PostgresUrl;

import dev.langchain4j.data.document.Document;
import dev.langchain4j.data.document.DocumentSplitter;
import dev.langchain4j.data.document.loader.ClassPathDocumentLoader;
import dev.langchain4j.data.document.splitter.DocumentSplitters;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.rag.DefaultRetrievalAugmentor;
import dev.langchain4j.rag.RetrievalAugmentor;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.ContentMetadata;
import dev.langchain4j.rag.content.injector.DefaultContentInjector;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.content.retriever.EmbeddingStoreContentRetriever;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.Result;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.EmbeddingStoreIngestor;
import dev.langchain4j.store.embedding.IngestionResult;
import dev.langchain4j.store.embedding.inmemory.InMemoryEmbeddingStore;
import dev.langchain4j.store.embedding.pgvector.PgVectorEmbeddingStore;

/**
 * Lesson 06: "naive" RAG end to end.
 *
 * <p>Indexing (offline, once): load documents, split them into segments, embed each segment and
 * store vector plus text plus metadata. Answering (per question): embed the question, fetch the
 * nearest segments, inject them into the user message, let the model answer from them.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class RagBasics {

    /** Classpath folder of the shop's policy documents. */
    public static final String POLICIES = "kb/policies";

    /** The service: {@code Result} exposes the retrieved {@link Content} as {@code sources()}. */
    public interface ShopQa {
        Result<String> ask(String question);
    }

    /** One citation of an answer. */
    public record Citation(String fileName, int index, double score) {
    }

    /** Answer text plus where it came from. */
    public record CitedAnswer(String answer, List<Citation> citations) {
    }

    private RagBasics() {
    }

    /**
     * Loads every file of a classpath folder. The loader sets {@code file_name} metadata; the order
     * of a directory listing is not guaranteed, so sort for reproducible ingestion.
     */
    public static List<Document> load(String classpathFolder) {
        return ClassPathDocumentLoader.loadDocuments(classpathFolder).stream()
                .sorted(Comparator.comparing(d -> d.metadata().getString(Document.FILE_NAME)))
                .toList();
    }

    /**
     * Paragraph, then sentence, then word splitting with a 220 character budget. Every segment gets
     * an {@code index} metadata entry (its position in the document) next to {@code file_name}.
     */
    public static DocumentSplitter splitter() {
        return DocumentSplitters.recursive(220, 0);
    }

    /** Splits, embeds and stores; returns the embedding token usage (what indexing costs). */
    public static IngestionResult ingest(List<Document> documents, EmbeddingModel embeddingModel, EmbeddingStore<TextSegment> store) {
        return EmbeddingStoreIngestor.builder()
                .documentSplitter(splitter())
                .embeddingModel(embeddingModel)
                .embeddingStore(store)
                .build()
                .ingest(documents);
    }

    public static InMemoryEmbeddingStore<TextSegment> inMemoryStore() {
        return new InMemoryEmbeddingStore<>();
    }

    /**
     * A pgvector store from a parsed URL. {@code PgVectorEmbeddingStore.builder()} insists on a
     * non-blank password, but local Postgres often uses trust auth with no password, so the store is
     * built from a {@code DataSource} instead. {@code dimension} must equal the embedding model's.
     *
     * @param dropTableFirst true for tests (start clean); never in production
     */
    public static PgVectorEmbeddingStore pgVectorStore(PostgresUrl url, String table, boolean dropTableFirst) {
        return PgVectorEmbeddingStore.datasourceBuilder()
                .datasource(url.dataSource())
                .table(table)
                .dimension(FakeEmbeddingModel.DIMENSION)
                .createTable(true)
                .dropTableFirst(dropTableFirst)
                .build();
    }

    /** Top {@code maxResults} segments with a relevance score of at least {@code minScore} (0..1). */
    public static ContentRetriever retriever(EmbeddingStore<TextSegment> store, EmbeddingModel embeddingModel,
                                             int maxResults, double minScore) {
        return EmbeddingStoreContentRetriever.builder()
                .embeddingStore(store)
                .embeddingModel(embeddingModel)
                .maxResults(maxResults)
                .minScore(minScore)
                .build();
    }

    /**
     * The augmentor with a content injector that renders {@code file_name} and {@code index} next to
     * each passage, so the model can cite them. The default injector renders text only.
     */
    public static RetrievalAugmentor augmentor(ContentRetriever retriever) {
        return DefaultRetrievalAugmentor.builder()
                .contentRetriever(retriever)
                .contentInjector(DefaultContentInjector.builder()
                        .metadataKeysToInclude(List.of(Document.FILE_NAME, "index"))
                        .build())
                .build();
    }

    public static ShopQa qa(ChatModel model, RetrievalAugmentor augmentor) {
        return AiServices.builder(ShopQa.class).chatModel(model).retrievalAugmentor(augmentor).build();
    }

    /** Builds citations from what was actually retrieved (never trust citations the model invents). */
    public static CitedAnswer cite(Result<String> result) {
        List<Citation> citations = result.sources().stream()
                .map(c -> new Citation(
                        c.textSegment().metadata().getString(Document.FILE_NAME),
                        Integer.parseInt(c.textSegment().metadata().getString("index")),
                        round((Double) c.metadata().get(ContentMetadata.SCORE))))
                .toList();
        return new CitedAnswer(result.content(), citations);
    }

    private static double round(Double score) {
        return score == null ? 0.0 : Math.round(score * 10_000.0) / 10_000.0;
    }
}
