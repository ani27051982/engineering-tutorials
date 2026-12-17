package com.tutorials.springai1.embedding;

import java.util.Comparator;
import java.util.List;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.stereotype.Service;

import com.tutorials.springai1.catalog.Book;
import com.tutorials.springai1.catalog.BookCatalog;

/**
 * Embeddings: turning text into vectors so that "similar meaning" becomes "small angle".
 *
 * <p>An {@link EmbeddingModel} maps text to a fixed-length {@code float[]}. Comparing two vectors
 * with cosine similarity (1 = same direction, 0 = unrelated) gives a semantic score that keyword
 * search cannot. This class ranks book summaries against a query by hand, which is exactly what a
 * vector store does internally (see the rag package for the real thing).
 *
 * @author Animesh Kumar Dubey
 */
@Service
public class SemanticSearch {

    private final EmbeddingModel embeddingModel;

    private final BookCatalog catalog;

    /**
     * Creates the service.
     *
     * @param embeddingModel the embedding model (the fake one in the offline profile)
     * @param catalog        the books to search
     */
    public SemanticSearch(EmbeddingModel embeddingModel, BookCatalog catalog) {
        this.embeddingModel = embeddingModel;
        this.catalog = catalog;
    }

    /**
     * Embeds one text.
     *
     * @param text any text
     * @return its vector
     */
    public float[] embed(String text) {
        return embeddingModel.embed(text);
    }

    /**
     * Embeds several texts in one request (one network round trip with a real provider).
     *
     * @param texts the texts
     * @return the full response, including metadata such as the model name
     */
    public EmbeddingResponse embedAll(List<String> texts) {
        return embeddingModel.embedForResponse(texts);
    }

    /**
     * Cosine similarity of two texts.
     *
     * @param a first text
     * @param b second text
     * @return similarity in [-1, 1]; for the fake model in [0, 1]
     */
    public double similarity(String a, String b) {
        // SimpleVectorStore exposes its math helper; no need to write the dot product ourselves.
        return SimpleVectorStore.EmbeddingMath.cosineSimilarity(embed(a), embed(b));
    }

    /**
     * Ranks all books by how similar their summary is to the query.
     *
     * @param query free text, e.g. "a hacker in cyberspace"
     * @param topK  how many results to return
     * @return the best matches, most similar first
     */
    public List<Match> rankBooks(String query, int topK) {
        float[] q = embed(query);
        return catalog.findAll().stream()
                .map(b -> new Match(b, SimpleVectorStore.EmbeddingMath.cosineSimilarity(q, embed(b.summary()))))
                // Ties keep catalogue order because the sort is stable.
                .sorted(Comparator.comparingDouble(Match::score).reversed())
                .limit(topK)
                .toList();
    }

    /**
     * One search hit.
     *
     * @param book  the book
     * @param score cosine similarity between the query and the book summary
     */
    public record Match(Book book, double score) {
    }
}
