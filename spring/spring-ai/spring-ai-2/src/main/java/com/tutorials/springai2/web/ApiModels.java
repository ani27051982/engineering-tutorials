package com.tutorials.springai2.web;

import java.util.List;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Request and response bodies of the REST API, grouped in one place.
 *
 * <p>Records give immutable DTOs with JSON (de)serialisation for free; Bean Validation annotations
 * reject bad input before it costs a model call (blank questions, absurdly long prompts).
 *
 * @author Animesh Kumar Dubey
 */
public final class ApiModels {

    private ApiModels() {
        // namespace only
    }

    /**
     * A question for the assistant.
     *
     * @param question the user's text, 1 to 500 characters
     */
    public record Question(@NotBlank @Size(max = 500) String question) {
    }

    /**
     * A chat message within a conversation.
     *
     * @param message the user's text, 1 to 500 characters
     */
    public record ChatMessage(@NotBlank @Size(max = 500) String message) {
    }

    /**
     * A question that may use tools on behalf of a member.
     *
     * @param question the user's text
     * @param memberId the signed-in member (in a real app: from the security context, not the body)
     */
    public record ToolQuestion(@NotBlank @Size(max = 500) String question, @NotBlank String memberId) {
    }

    /**
     * A plain answer.
     *
     * @param answer the assistant's text
     */
    public record Answer(String answer) {
    }

    /**
     * A RAG answer with the ids of the documents it was based on (show them as citations).
     *
     * @param answer  the assistant's text
     * @param sources ids of the retrieved documents
     */
    public record SourcedAnswer(String answer, List<String> sources) {
    }

    /**
     * One remembered message of a conversation.
     *
     * @param role "user" or "assistant"
     * @param text the message text
     */
    public record HistoryEntry(String role, String text) {
    }

    /**
     * One semantic search hit.
     *
     * @param id    book id
     * @param title book title
     * @param score cosine similarity, rounded to 3 decimals
     */
    public record SearchHit(String id, String title, double score) {
    }

    /**
     * Validated query parameter holder for /api/books/search.
     *
     * @param q    query text
     * @param topK number of results, 1 to 8; null (parameter missing) means 3
     */
    public record SearchQuery(@NotBlank String q, @Min(1) @Max(8) Integer topK) {

        /**
         * The requested number of results, defaulting to 3.
         *
         * @return topK or 3
         */
        public int topKOrDefault() {
            return topK == null ? 3 : topK;
        }
    }
}
