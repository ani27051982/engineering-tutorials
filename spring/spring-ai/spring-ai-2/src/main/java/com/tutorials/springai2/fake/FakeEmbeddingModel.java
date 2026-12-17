package com.tutorials.springai2.fake;

import java.util.ArrayList;
import java.util.List;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.embedding.EmbeddingResponseMetadata;

/**
 * A deterministic, offline {@link EmbeddingModel} based on "hashed bag of words".
 *
 * <p>Each content word (see {@link Words#contentWords(String)}) is hashed into one of
 * {@link #dimensions()} buckets and counted; the vector is then normalised to length 1. Texts that
 * share words therefore point in similar directions and get a high cosine similarity, which is all
 * a vector store needs. Real embedding models also capture synonyms ("car" ~ "automobile"); this
 * one does not, and the tutorial texts are written with that in mind.
 *
 * <p>{@link String#hashCode()} is specified by the JDK, so the vectors are identical on every
 * machine and every run: golden files can safely contain similarity scores.
 *
 * @author Animesh Kumar Dubey
 */
public class FakeEmbeddingModel implements EmbeddingModel {

    /** Model name reported in response metadata. */
    public static final String MODEL_NAME = "fake-hash-embedding";

    private final int dimensions;

    /**
     * Creates the model.
     *
     * @param dimensions vector length; more buckets means fewer hash collisions between words
     */
    public FakeEmbeddingModel(int dimensions) {
        if (dimensions < 2) {
            throw new IllegalArgumentException("dimensions must be at least 2");
        }
        this.dimensions = dimensions;
    }

    /**
     * Embeds every input of the request.
     *
     * @param request texts to embed (options are ignored by the fake)
     * @return one embedding per input, in the same order, with their index set
     */
    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        List<Embedding> embeddings = new ArrayList<>();
        List<String> inputs = request.getInstructions();
        for (int i = 0; i < inputs.size(); i++) {
            embeddings.add(new Embedding(vectorOf(inputs.get(i)), i));
        }
        // Metadata carries the model name, like a real provider response would.
        return new EmbeddingResponse(embeddings, new EmbeddingResponseMetadata(MODEL_NAME, null));
    }

    /**
     * Embeds a document's text (vector stores call this for every document they store).
     *
     * @param document the document
     * @return its vector
     */
    @Override
    public float[] embed(Document document) {
        return vectorOf(getEmbeddingContent(document));
    }

    /**
     * The fixed vector length; overriding avoids the default implementation, which would embed a
     * dummy text just to measure it.
     *
     * @return number of dimensions
     */
    @Override
    public int dimensions() {
        return dimensions;
    }

    /** Hashed bag of words, L2-normalised. */
    float[] vectorOf(String text) {
        float[] vector = new float[dimensions];
        List<String> words = Words.contentWords(text == null ? "" : text);
        if (words.isEmpty()) {
            // A zero vector has no direction and would make cosine similarity divide by zero.
            vector[0] = 1f;
            return vector;
        }
        for (String word : words) {
            // floorMod keeps the bucket positive even for negative hash codes.
            vector[Math.floorMod(word.hashCode(), dimensions)] += 1f;
        }
        double norm = 0;
        for (float v : vector) {
            norm += v * v;
        }
        float scale = (float) (1.0 / Math.sqrt(norm));
        for (int i = 0; i < vector.length; i++) {
            vector[i] *= scale;
        }
        return vector;
    }
}
