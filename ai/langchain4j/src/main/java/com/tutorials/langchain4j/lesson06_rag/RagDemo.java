package com.tutorials.langchain4j.lesson06_rag;

import java.util.List;

import com.tutorials.langchain4j.fakes.FakeEmbeddingModel;

import dev.langchain4j.data.document.Document;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.IngestionResult;
import dev.langchain4j.store.embedding.inmemory.InMemoryEmbeddingStore;

/**
 * Lesson 06 entry point (in-memory store; the pgvector path runs in the integration tests).
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class RagDemo {

    private RagDemo() {
    }

    public static void main(String[] args) {
        System.out.println("== 06-rag ==");
        List<Document> documents = RagBasics.load(RagBasics.POLICIES);
        List<TextSegment> segments = RagBasics.splitter().splitAll(documents);
        System.out.println("documents:  " + documents.size() + ", segments: " + segments.size());

        FakeEmbeddingModel embeddings = new FakeEmbeddingModel();
        InMemoryEmbeddingStore<TextSegment> store = RagBasics.inMemoryStore();
        IngestionResult ingestion = RagBasics.ingest(documents, embeddings, store);
        System.out.println("ingested:   " + ingestion.tokenUsage().inputTokenCount() + " embedding tokens");

        RagBasics.ShopQa qa = RagBasics.qa(RagModel.model(),
                RagBasics.augmentor(RagBasics.retriever(store, embeddings, 3, 0.55)));
        for (String question : List.of(
                "How long does standard shipping take?",
                "Can I return a worn helmet?",
                "Does the warranty cover crash damage?",
                "Do you sell skateboards?")) {
            RagBasics.CitedAnswer answer = RagBasics.cite(qa.ask(question));
            System.out.println("Q: " + question);
            System.out.println("A: " + answer.answer());
            answer.citations().forEach(c ->
                    System.out.println("   source " + c.fileName() + "#" + c.index() + " score=" + c.score()));
        }
    }
}
