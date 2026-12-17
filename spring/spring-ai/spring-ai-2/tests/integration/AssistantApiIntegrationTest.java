package integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient;

import com.tutorials.springai2.LibraryAssistantApplication;
import com.tutorials.springai2.structured.BookRecommendation;
import com.tutorials.springai2.web.ApiModels.Answer;
import com.tutorials.springai2.web.ApiModels.HistoryEntry;
import com.tutorials.springai2.web.ApiModels.SourcedAnswer;

/**
 * End-to-end tests over real HTTP: embedded Tomcat on a random port, JSON in and out, the whole
 * stack (controller, ChatClient, advisors, tools, vector store, fake models).
 *
 * <p>Boot 4 / Framework 7 style: {@link RestTestClient} (new in Framework 7, the blocking sibling of
 * WebTestClient) instead of {@code TestRestTemplate}, which moved to the optional
 * {@code spring-boot-resttestclient} module. {@link AutoConfigureRestTestClient} binds the client to
 * the random port of the running server.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@SpringBootTest(classes = LibraryAssistantApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
class AssistantApiIntegrationTest {

    /** Pre-configured with the random port; asserts status, headers and body fluently. */
    @Autowired
    private RestTestClient http;

    /** POSTs JSON, expects 200 OK and converts the body (Jackson 3 under the hood). */
    private <T> T post(String path, Object body, Class<T> type) {
        return http.post().uri(path).contentType(MediaType.APPLICATION_JSON).body(body)
                .exchange()
                .expectStatus().isOk()
                .expectBody(type)
                .returnResult()
                .getResponseBody();
    }

    /** GETs JSON into a generic type such as {@code List<Map<String, Object>>}; {vars} are URI-encoded. */
    private <T> T get(String path, ParameterizedTypeReference<T> type, Object... uriVariables) {
        return http.get().uri(path, uriVariables).exchange().expectStatus().isOk().expectBody(type).returnResult().getResponseBody();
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

        List<HistoryEntry> history = get("/api/assistant/chat/it-memory/history",
                new ParameterizedTypeReference<List<HistoryEntry>>() {
                });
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
        List<Map<String, Object>> hits = get("/api/books/search?q={q}&topK=2",
                new ParameterizedTypeReference<List<Map<String, Object>>>() {
                }, "white whale");
        assertThat(hits).hasSize(2);
        assertThat(hits.get(0)).containsEntry("id", "moby-dick");
    }

    @Test
    void invalidInputGivesProblemDetail() {
        Map<String, Object> body = http.post().uri("/api/assistant/tools")
                .contentType(MediaType.APPLICATION_JSON).body(Map.of("question", "hi"))
                .exchange()
                .expectStatus().isBadRequest()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody(new ParameterizedTypeReference<Map<String, Object>>() {
                })
                .returnResult()
                .getResponseBody();
        assertThat(body).containsEntry("status", 400);
        @SuppressWarnings("unchecked")
        Map<String, Object> errors = (Map<String, Object>) body.get("errors");
        assertThat(errors).containsKey("memberId");
    }
}
