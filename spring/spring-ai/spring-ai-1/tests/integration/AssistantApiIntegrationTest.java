package integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import com.tutorials.springai1.LibraryAssistantApplication;
import com.tutorials.springai1.structured.BookRecommendation;
import com.tutorials.springai1.web.ApiModels.Answer;
import com.tutorials.springai1.web.ApiModels.HistoryEntry;
import com.tutorials.springai1.web.ApiModels.SourcedAnswer;

/**
 * End-to-end tests over real HTTP: embedded Tomcat on a random port, JSON in and out, the whole
 * stack (controller, ChatClient, advisors, tools, vector store, fake models).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@SpringBootTest(classes = LibraryAssistantApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AssistantApiIntegrationTest {

    /** Pre-configured with the random port; does not throw on 4xx, so error bodies can be checked. */
    @Autowired
    private TestRestTemplate http;

    private <T> T post(String path, Object body, Class<T> type) {
        ResponseEntity<T> response = http.postForEntity(path, body, type);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return response.getBody();
    }

    @Test
    void askUsesTheLibrarianPersona() {
        Answer answer = post("/api/assistant/ask", Map.of("question", "hello"), Answer.class);
        assertThat(answer.answer()).startsWith("[friendly librarian] Hello!");
    }

    @Test
    void conversationIsRememberedAcrossHttpRequests() {
        post("/api/assistant/chat/it-memory", Map.of("message", "My name is Linus"), Answer.class);
        Answer answer = post("/api/assistant/chat/it-memory", Map.of("message", "What is my name?"), Answer.class);
        assertThat(answer.answer()).isEqualTo("Your name is Linus.");

        List<HistoryEntry> history = http.exchange("/api/assistant/chat/it-memory/history", HttpMethod.GET, null,
                new ParameterizedTypeReference<List<HistoryEntry>>() {
                }).getBody();
        assertThat(history).extracting(HistoryEntry::role).containsExactly("user", "assistant", "user", "assistant");
    }

    @Test
    void recommendReturnsJsonOfTheRecord() {
        BookRecommendation rec = post("/api/assistant/recommend", Map.of("question", "an adventure"), BookRecommendation.class);
        assertThat(rec.title()).isEqualTo("Moby-Dick");
        assertThat(rec.author()).isEqualTo("Herman Melville");
    }

    @Test
    void toolsCanReadAndAct() {
        Answer availability = post("/api/assistant/tools",
                Map.of("question", "Is Foundation available?", "memberId", "M-1"), Answer.class);
        assertThat(availability.answer()).endsWith("Foundation: 0 of 3 copies available");
        Answer reservation = post("/api/assistant/tools",
                Map.of("question", "Reserve Foundation please", "memberId", "M-1"), Answer.class);
        assertThat(reservation.answer()).isEqualTo("Reserved Foundation for member M-1 (reservation R-M-1-foundation)");
    }

    @Test
    void ragAnswerComesWithSources() {
        SourcedAnswer answer = post("/api/assistant/rag", Map.of("question", "Are there late fees for e-books?"),
                SourcedAnswer.class);
        assertThat(answer.answer()).isEqualTo("There are no late fees for e-books.");
        assertThat(answer.sources()).isNotEmpty().allMatch(id -> id.startsWith("policy-"));
    }

    @Test
    void semanticSearchOverHttp() {
        List<Map<String, Object>> hits = http.exchange("/api/books/search?q=white whale&topK=2", HttpMethod.GET, null,
                new ParameterizedTypeReference<List<Map<String, Object>>>() {
                }).getBody();
        assertThat(hits).hasSize(2);
        assertThat(hits.get(0)).containsEntry("id", "moby-dick");
    }

    @Test
    void invalidInputGivesProblemDetail() {
        ResponseEntity<Map<String, Object>> response = http.exchange("/api/assistant/tools", HttpMethod.POST,
                new org.springframework.http.HttpEntity<>(Map.of("question", "hi")),
                new ParameterizedTypeReference<Map<String, Object>>() {
                });
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(response.getBody()).containsEntry("status", 400);
        @SuppressWarnings("unchecked")
        Map<String, Object> errors = (Map<String, Object>) response.getBody().get("errors");
        assertThat(errors).containsKey("memberId");
    }
}
