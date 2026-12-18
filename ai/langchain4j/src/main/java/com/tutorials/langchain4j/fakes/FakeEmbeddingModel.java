package com.tutorials.langchain4j.fakes;

import java.util.List;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.model.output.TokenUsage;

/**
 * STAND-IN, not a LangChain4j class: a deterministic "hashed bag of words" {@link EmbeddingModel}.
 *
 * <p>Each content word (see {@link Words#contentWords(String)}) is hashed into one of
 * {@link #DIMENSION} buckets; the vector is L2-normalised, so cosine similarity measures shared
 * vocabulary. {@link String#hashCode()} is specified by the JLS, so vectors are identical on every
 * JVM and every run, which is what lets golden files pin retrieval scores.
 *
 * <p>It is not semantic: "parcel" and "package" do not match. That is exactly the weakness the
 * advanced RAG lesson fixes with query expansion.
 *
 * <p>Implementation note: in 1.x the abstract-looking methods form a cycle by default
 * ({@code embedAll} calls {@code embed(EmbeddingRequest)}, which calls {@code doEmbed}, which calls
 * {@code embedAll}). A model must override one of them; this one overrides {@code embedAll}.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class FakeEmbeddingModel implements EmbeddingModel {

    /** Vector size; the pgvector table must be created with the same dimension. */
    public static final int DIMENSION = 512;

    @Override
    public Response<List<Embedding>> embedAll(List<TextSegment> segments) {
        List<Embedding> embeddings = segments.stream().map(s -> embedText(s.text())).toList();
        int tokens = segments.stream().mapToInt(s -> Words.count(s.text())).sum();
        return Response.from(embeddings, new TokenUsage(tokens));
    }

    /** The vector for one text. */
    public static Embedding embedText(String text) {
        float[] vector = new float[DIMENSION];
        for (String word : Words.contentWords(text)) {
            vector[Math.floorMod(word.hashCode(), DIMENSION)] += 1f;
        }
        double norm = 0;
        for (float v : vector) {
            norm += v * v;
        }
        if (norm == 0) {
            vector[0] = 1f; // no content words: a fixed unit vector instead of NaN similarities
            return new Embedding(vector);
        }
        float inv = (float) (1.0 / Math.sqrt(norm));
        for (int i = 0; i < vector.length; i++) {
            vector[i] *= inv;
        }
        return new Embedding(vector);
    }

    @Override
    public int dimension() {
        return DIMENSION;
    }

    @Override
    public String modelName() {
        return "fake-hashed-bag-of-words-" + DIMENSION;
    }
}
