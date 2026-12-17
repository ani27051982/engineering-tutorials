package regression;

import java.util.Map;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient;

import com.tutorials.springai2.LibraryAssistantApplication;

import support.Golden;

/**
 * Golden HTTP responses: the exact JSON the API returns for representative requests.
 *
 * <p>Because the models are deterministic fakes, any change in these files means the app's
 * behaviour changed (a prompt, an advisor, a converter, the ETL settings, ...). Review the diff;
 * if intended, run {@code make golden}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
@SpringBootTest(classes = LibraryAssistantApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
class GoldenHttpResponsesTest {

    /** Framework 7's RestTestClient, bound to the random port by Boot 4's test auto-configuration. */
    @Autowired
    private RestTestClient http;

    /** POSTs JSON and returns the raw body, whatever the status (error bodies are golden too). */
    private String post(String path, Map<String, String> body) {
        return http.post().uri(path).contentType(MediaType.APPLICATION_JSON).body(body)
                .exchange().expectBody(String.class).returnResult().getResponseBody();
    }

    /** GETs and returns the raw body; {vars} in the path are filled and URI-encoded. */
    private String get(String path, Object... uriVariables) {
        return http.get().uri(path, uriVariables).exchange().expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody();
    }

    @Test
    void recommendFantasy() {
        Golden.assertJsonMatches("http-recommend-fantasy.json",
                post("/api/assistant/recommend", Map.of("question", "a fantasy book")));
    }

    @Test
    void ragLoanPeriodWithSources() {
        Golden.assertJsonMatches("http-rag-loan-period.json",
                post("/api/assistant/rag", Map.of("question", "How long is the loan period?")));
    }

    @Test
    void ragSaturdayHours() {
        Golden.assertJsonMatches("http-rag-saturday.json",
                post("/api/assistant/rag", Map.of("question", "When is the library open on Saturday?")));
    }

    @Test
    void semanticSearchScores() {
        Golden.assertJsonMatches("http-search-dragon.json",
                get("/api/books/search?q={q}&topK=3", "a dragon guards the treasure"));
    }

    @Test
    void toolAnswers() {
        String json = "{\"availability\":" + post("/api/assistant/tools",
                Map.of("question", "Is The Name of the Rose available?", "memberId", "M-3"))
                + ",\"lateFee\":" + post("/api/assistant/tools",
                Map.of("question", "What is the late fee for 50 days late?", "memberId", "M-3"))
                + "}";
        Golden.assertJsonMatches("http-tools.json", json);
    }

    @Test
    void conversationHistory() {
        post("/api/assistant/chat/golden", Map.of("message", "Hello, my name is Ada"));
        post("/api/assistant/chat/golden", Map.of("message", "What is my name?"));
        Golden.assertJsonMatches("http-chat-history.json",
                get("/api/assistant/chat/golden/history"));
    }

    @Test
    void validationProblemDetail() {
        Golden.assertJsonMatches("http-problem-blank-question.json",
                post("/api/assistant/ask", Map.of("question", "")));
    }
}
