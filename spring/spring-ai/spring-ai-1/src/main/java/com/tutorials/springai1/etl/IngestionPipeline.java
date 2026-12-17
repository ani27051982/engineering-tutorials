package com.tutorials.springai1.etl;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.document.Document;
import org.springframework.ai.document.DocumentWriter;
import org.springframework.ai.model.transformer.KeywordMetadataEnricher;
import org.springframework.ai.reader.JsonReader;
import org.springframework.ai.reader.TextReader;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

/**
 * ETL for RAG: Extract documents, Transform them (split, enrich), Load them into a vector store.
 *
 * <p>Spring AI models each step as a functional interface: {@code DocumentReader} is a
 * {@code Supplier<List<Document>>}, {@code DocumentTransformer} a
 * {@code Function<List<Document>, List<Document>>} and {@link DocumentWriter} a
 * {@code Consumer<List<Document>>} (every VectorStore is one). Pipelines are therefore plain method
 * calls you can test step by step.
 *
 * @author Animesh Kumar Dubey
 */
@Component
public class IngestionPipeline {

    /** Metadata key telling policies and book blurbs apart (used by filter expressions in RAG). */
    public static final String TYPE = "type";

    private final Resource policies;

    private final Resource books;

    private final ChatModel chatModel;

    /**
     * Creates the pipeline.
     *
     * @param policies  the library policy text
     * @param books     the book blurbs as JSON
     * @param chatModel model used by the keyword enricher
     */
    public IngestionPipeline(@Value("classpath:/docs/library-policies.txt") Resource policies,
                             @Value("classpath:/docs/books.json") Resource books,
                             ChatModel chatModel) {
        this.policies = policies;
        this.books = books;
        this.chatModel = chatModel;
    }

    /**
     * Extract: the policy text as one big document with source metadata.
     *
     * @return a single document
     */
    public List<Document> readPolicies() {
        TextReader reader = new TextReader(policies);
        reader.getCustomMetadata().put(TYPE, "policy");
        return reader.get();
    }

    /**
     * Extract: one document per JSON object, built from the chosen keys; other fields become metadata.
     *
     * @return one document per book
     */
    public List<Document> readBooks() {
        // The metadata generator decides which JSON fields are kept as filterable metadata.
        JsonReader reader = new JsonReader(books,
                json -> Map.of(TYPE, "book", "bookId", json.get("id"), "genre", json.get("genre")),
                "title", "author", "summary");
        return reader.get();
    }

    /**
     * Transform: split long documents into chunks that fit an embedding model's input and make
     * retrieval precise (a chunk about late fees beats a whole handbook).
     *
     * @param documents documents to split
     * @return the chunks, metadata copied from their parent
     */
    public List<Document> split(List<Document> documents) {
        TokenTextSplitter splitter = TokenTextSplitter.builder()
                .withChunkSize(40)          // target size in tokens (cl100k_base encoding)
                .withMinChunkSizeChars(20)  // do not cut at punctuation before this many characters
                .withMinChunkLengthToEmbed(5)
                .withMaxNumChunks(100)
                .withKeepSeparator(true)
                .build();
        return splitter.apply(documents);
    }

    /**
     * Transform: ask the model for keywords and store them as metadata ("excerpt_keywords").
     *
     * @param documents documents to enrich
     * @return the same documents with keyword metadata
     */
    public List<Document> enrich(List<Document> documents) {
        return KeywordMetadataEnricher.builder(chatModel).keywordCount(3).build().apply(documents);
    }

    /**
     * Transform: replace the random ids the readers and splitter assign with stable ones.
     *
     * <p>Stable ids let you re-run ingestion without duplicates (most vector stores upsert by id)
     * and make search results reproducible.
     *
     * @param documents documents with random ids
     * @param prefix    id prefix, e.g. "policy"
     * @return copies with ids prefix-0, prefix-1, ...
     */
    public static List<Document> withStableIds(List<Document> documents, String prefix) {
        List<Document> out = new ArrayList<>();
        for (int i = 0; i < documents.size(); i++) {
            Document d = documents.get(i);
            out.add(Document.builder()
                    .id(prefix + "-" + i)
                    .text(d.getText())
                    .metadata(new LinkedHashMap<>(d.getMetadata()))
                    .build());
        }
        return out;
    }

    /**
     * The whole pipeline: read, split, enrich, re-id, write.
     *
     * @param writer where to load the documents, typically a VectorStore
     * @return every document that was written
     */
    public List<Document> ingestInto(DocumentWriter writer) {
        List<Document> policyChunks = withStableIds(enrich(split(readPolicies())), "policy");
        List<Document> bookDocs = withStableIds(readBooks(), "book");
        List<Document> all = new ArrayList<>(policyChunks);
        all.addAll(bookDocs);
        // Load: the writer (vector store) embeds each document and stores vector + text + metadata.
        writer.accept(all);
        return all;
    }
}
