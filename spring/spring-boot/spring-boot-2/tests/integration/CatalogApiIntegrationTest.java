package integration;

import com.tutorials.springboot2.SpringBoot2TutorialApplication;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.tutorials.springboot2.catalog.BookRequest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import support.SampleBooks;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * End-to-end test: the whole application on a random port, called over real HTTP.
 *
 * <p>{@code webEnvironment = RANDOM_PORT} starts embedded Tomcat on a free port; Boot then provides a
 * {@link TestRestTemplate} already pointing at it (relative URLs work). Everything is real: Tomcat,
 * Jackson, validation, the service, Hibernate and H2. Responses are read as Jackson {@link JsonNode}
 * trees, which is what a client in another language would see.
 *
 * <p>{@code classes = SpringBoot2TutorialApplication.class} is needed because the tests live in the
 * packages {@code unit/integration/regression}, outside {@code com.tutorials.springboot2}; Boot's usual
 * "search the package hierarchy upwards for {@code @SpringBootConfiguration}" would find nothing.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@SpringBootTest(classes = SpringBoot2TutorialApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CatalogApiIntegrationTest {

    @Autowired
    private TestRestTemplate http;

    @Test
    void createReadListAndDeleteABook() {
        BookRequest request = SampleBooks.book(SampleBooks.isbn13("979100000001"), "Integration Testing", "Iris Tan");

        ResponseEntity<JsonNode> created = http.postForEntity("/api/books", request, JsonNode.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getHeaders().getLocation()).isNotNull();
        long id = created.getBody().get("id").asLong();

        // GET the Location the server returned.
        JsonNode read = http.getForObject(created.getHeaders().getLocation(), JsonNode.class);
        assertThat(read.get("title").asText()).isEqualTo("Integration Testing");

        JsonNode byAuthor = http.getForObject("/api/books?author=iris tan", JsonNode.class);
        assertThat(byAuthor).hasSize(1);
        assertThat(byAuthor.get(0).get("id").asLong()).isEqualTo(id);

        ResponseEntity<Void> deleted = http.exchange("/api/books/" + id, HttpMethod.DELETE, null, Void.class);
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(http.getForEntity("/api/books/" + id, JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void secondBookWithTheSameIsbnIsRejected() {
        String isbn = SampleBooks.isbn13("979100000002");
        http.postForEntity("/api/books", SampleBooks.book(isbn, "First", "A"), JsonNode.class);

        ResponseEntity<JsonNode> again = http.postForEntity("/api/books", SampleBooks.book(isbn, "Second", "B"), JsonNode.class);

        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(again.getBody().get("error").asText()).isEqualTo("duplicate-isbn");
    }

    @Test
    void simultaneousRequestsForOneIsbnCreateOneBookAndTheRestAreConflicts() throws Exception {
        ExecutorService clients = Executors.newFixedThreadPool(8);
        try {
            for (int round = 0; round < 5; round++) {
                BookRequest request = SampleBooks.book(SampleBooks.isbn13("97910000010" + round), "Raced", "A");
                List<Callable<Integer>> calls = Collections.nCopies(8,
                        () -> http.postForEntity("/api/books", request, JsonNode.class).getStatusCodeValue());

                List<Integer> statuses = new ArrayList<>();
                for (Future<Integer> answer : clients.invokeAll(calls)) {
                    statuses.add(answer.get());
                }

                assertThat(statuses).containsExactlyInAnyOrder(201, 409, 409, 409, 409, 409, 409, 409);
            }
        } finally {
            clients.shutdownNow();
        }
    }

    @Test
    void simultaneousDeletesOfOneBookAreOne204AndThe404s() throws Exception {
        ExecutorService clients = Executors.newFixedThreadPool(8);
        try {
            for (int round = 0; round < 10; round++) {
                BookRequest request = SampleBooks.book(SampleBooks.isbn13("97910000020" + round), "Deleted", "A");
                long id = http.postForObject("/api/books", request, JsonNode.class).get("id").asLong();
                List<Callable<Integer>> calls = Collections.nCopies(8, () -> http.exchange("/api/books/" + id,
                        HttpMethod.DELETE, null, String.class).getStatusCodeValue());

                List<Integer> statuses = new ArrayList<>();
                for (Future<Integer> answer : clients.invokeAll(calls)) {
                    statuses.add(answer.get());
                }

                assertThat(statuses).containsExactlyInAnyOrder(204, 404, 404, 404, 404, 404, 404, 404);
            }
        } finally {
            clients.shutdownNow();
        }
    }

    @Test
    void wrongCheckDigitIsA400() {
        ResponseEntity<JsonNode> response = http.postForEntity("/api/books",
                SampleBooks.book("978-0-13-475759-0", "Typo", "A"), JsonNode.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().get("error").asText()).isEqualTo("invalid-isbn");
    }

    @Test
    void deletingAnUnknownBookIsA404() {
        ResponseEntity<JsonNode> response = http.exchange("/api/books/999999", HttpMethod.DELETE, null, JsonNode.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }
}
