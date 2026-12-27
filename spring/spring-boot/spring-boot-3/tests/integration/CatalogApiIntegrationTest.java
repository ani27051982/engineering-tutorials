package integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.tutorials.springboot3.SpringBoot3TutorialApplication;
import com.tutorials.springboot3.catalog.BookRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;
import support.SampleBooks;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * End-to-end CRUD over real HTTP, using {@link RestClient} as the test's HTTP client.
 *
 * <p>{@code @LocalServerPort} injects the random port. The client's {@code defaultStatusHandler}
 * accepts every status so the test can assert on 4xx responses instead of catching exceptions.
 * ({@code TestRestTemplate} still works in Boot 3; Boot 4 adds {@code RestTestClient}.)
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@SpringBootTest(classes = SpringBoot3TutorialApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CatalogApiIntegrationTest {

    @LocalServerPort
    private int port;

    private RestClient http;

    @BeforeEach
    void setUp() {
        http = RestClient.builder()
                .baseUrl("http://localhost:" + port)
                .defaultStatusHandler(status -> true, (request, response) -> { }) // never throw
                .build();
    }

    @Test
    void createReadAndDelete() {
        ResponseEntity<JsonNode> created = http.post().uri("/api/books").contentType(MediaType.APPLICATION_JSON)
                .body(SampleBooks.book(SampleBooks.isbn13("979300000001"), "Records in Practice", "Rita Ray"))
                .retrieve().toEntity(JsonNode.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        JsonNode read = http.get().uri(created.getHeaders().getLocation()).retrieve().body(JsonNode.class);
        assertThat(read.get("author").asText()).isEqualTo("Rita Ray");

        long id = read.get("id").asLong();
        assertThat(http.delete().uri("/api/books/{id}", id).retrieve().toBodilessEntity().getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(http.get().uri("/api/books/{id}", id).retrieve().toBodilessEntity().getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void duplicateIsAConflictProblem() {
        String isbn = SampleBooks.isbn13("979300000002");
        http.post().uri("/api/books").contentType(MediaType.APPLICATION_JSON)
                .body(SampleBooks.book(isbn, "One", "A")).retrieve().toBodilessEntity();

        ResponseEntity<JsonNode> again = http.post().uri("/api/books").contentType(MediaType.APPLICATION_JSON)
                .body(SampleBooks.book(isbn, "Two", "B")).retrieve().toEntity(JsonNode.class);

        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(again.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(again.getBody().get("type").asText()).endsWith("/duplicate-isbn");
    }

    @Test
    void simultaneousRequestsForOneIsbnCreateOneBookAndTheRestAreConflicts() throws Exception {
        try (ExecutorService clients = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int round = 0; round < 5; round++) {
                BookRequest request = SampleBooks.book(SampleBooks.isbn13("97930000010" + round), "Raced", "A");
                List<Callable<Integer>> calls = Collections.nCopies(8, () -> http.post().uri("/api/books")
                        .contentType(MediaType.APPLICATION_JSON).body(request)
                        .retrieve().toBodilessEntity().getStatusCode().value());

                List<Integer> statuses = new ArrayList<>();
                for (Future<Integer> answer : clients.invokeAll(calls)) {
                    statuses.add(answer.get());
                }

                assertThat(statuses).containsExactlyInAnyOrder(201, 409, 409, 409, 409, 409, 409, 409);
            }
        }
    }

    @Test
    void simultaneousDeletesOfOneBookAreOne204AndThe404s() throws Exception {
        try (ExecutorService clients = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int round = 0; round < 10; round++) {
                BookRequest request = SampleBooks.book(SampleBooks.isbn13("97930000020" + round), "Deleted", "A");
                long id = http.post().uri("/api/books").contentType(MediaType.APPLICATION_JSON).body(request)
                        .retrieve().body(JsonNode.class).get("id").asLong();
                List<Callable<Integer>> calls = Collections.nCopies(8, () -> http.delete().uri("/api/books/{id}", id)
                        .retrieve().toBodilessEntity().getStatusCode().value());

                List<Integer> statuses = new ArrayList<>();
                for (Future<Integer> answer : clients.invokeAll(calls)) {
                    statuses.add(answer.get());
                }

                assertThat(statuses).containsExactlyInAnyOrder(204, 404, 404, 404, 404, 404, 404, 404);
            }
        }
    }

    @Test
    void jdbcClientReportCountsTheNewAuthor() {
        http.post().uri("/api/books").contentType(MediaType.APPLICATION_JSON)
                .body(SampleBooks.book(SampleBooks.isbn13("979300000003"), "Report One", "Reporter X"))
                .retrieve().toBodilessEntity();

        JsonNode rows = http.get().uri("/api/reports/authors").retrieve().body(JsonNode.class);

        assertThat(rows.findValuesAsText("author")).contains("Reporter X");
    }

    @Test
    void unsupportedMediaTypeIsAlsoAProblem() {
        ResponseEntity<JsonNode> response = http.post().uri("/api/books").contentType(MediaType.TEXT_PLAIN)
                .body("hello").retrieve().toEntity(JsonNode.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        assertThat(response.getBody().get("status").asInt()).isEqualTo(415);
    }
}
