package regression;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.tutorials.springboot3.SpringBoot3TutorialApplication;
import java.util.Iterator;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import support.SampleBooks;

/**
 * Regression suite, part 2: named tests for behaviour that is easy to break. Each test name says
 * what it guards; each uses its own ISBNs.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
@SpringBootTest(classes = SpringBoot3TutorialApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BehaviourPinsTest {

    @Autowired
    private TestRestTemplate http;

    @Autowired
    private Environment environment;

    @Test
    void errorsUseTheProblemJsonMediaTypeNotPlainJson() {
        ResponseEntity<String> response = http.getForEntity("/api/books/424242", String.class);

        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
    }

    @Test
    void problemDocumentsNeverLeakStackTracesOrExceptionNames() {
        String body = http.getForEntity("/api/books/424243", String.class).getBody();

        assertThat(body).doesNotContain("Exception", "trace", "at com.");
    }

    @Test
    void recordJsonKeepsComponentOrder() {
        // Clients that diff JSON (and our golden files) rely on a stable field order.
        String isbn = SampleBooks.isbn13("979500000001");
        JsonNode created = http.postForObject("/api/books", SampleBooks.book(isbn, "Order", "Pin"), JsonNode.class);

        Iterator<String> names = created.fieldNames();
        assertThat(names).toIterable().containsExactly("id", "isbn", "title", "author", "publishedYear", "copies");
    }

    @Test
    void unknownJsonPropertiesAreIgnored() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        String body = "{\"isbn\":\"" + SampleBooks.isbn13("979500000002") + "\",\"title\":\"Extra\",\"author\":\"A\","
                + "\"publishedYear\":2020,\"copies\":1,\"colour\":\"blue\"}";

        assertThat(http.postForEntity("/api/books", new HttpEntity<>(body, headers), String.class).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
    }

    @Test
    void trailingSlashNoLongerMatches() {
        // Framework 6 turned trailing-slash matching off: /api/books/ is a different URL from /api/books.
        assertThat(http.getForEntity("/api/books/", String.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void virtualThreadsStayEnabled() {
        assertThat(environment.getProperty("spring.threads.virtual.enabled")).isEqualTo("true");
    }

    @Test
    void gracefulShutdownStaysConfigured() {
        assertThat(environment.getProperty("server.shutdown")).isEqualTo("graceful");
    }

    @Test
    void metricsNeverCarryTheHighCardinalityBookId() {
        http.getForObject("/api/books/1", String.class);

        String metric = http.getForObject("/actuator/metrics/catalog.book.lookup", String.class);

        assertThat(metric).doesNotContain("book.id");
    }
}
