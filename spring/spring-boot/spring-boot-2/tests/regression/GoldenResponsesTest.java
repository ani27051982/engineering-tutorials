package regression;

import com.tutorials.springboot2.SpringBoot2TutorialApplication;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import support.Golden;

/**
 * Regression suite, part 1: real HTTP responses compared with golden JSON files.
 *
 * <p>The database is seeded with the four sample books in insertion order, so ids 1-4 are stable.
 * This class only reads (or sends invalid requests), so the data never changes between tests.
 * Any change in field names, ordering, error shape or status mapping shows up as a readable diff.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
@SpringBootTest(classes = SpringBoot2TutorialApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "catalog.seed=true")
class GoldenResponsesTest {

    @Autowired
    private TestRestTemplate http;

    @Test
    void listOfSeededBooks() {
        Golden.assertJson("books-list", http.getForObject("/api/books", String.class));
    }

    @Test
    void singleBook() {
        Golden.assertJson("book-1", http.getForObject("/api/books/1", String.class));
    }

    @Test
    void notFoundError() {
        Golden.assertJson("error-not-found", http.getForEntity("/api/books/404", String.class).getBody());
    }

    @Test
    void validationError() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        String body = "{\"isbn\":\"12\",\"title\":\"\",\"author\":\"A\",\"publishedYear\":3000,\"copies\":1}";
        Golden.assertJson("error-validation",
                http.postForEntity("/api/books", new HttpEntity<>(body, headers), String.class).getBody());
    }

    @Test
    void aboutDocument() {
        Golden.assertJson("about", http.getForObject("/api/about", String.class));
    }

    @Test
    void catalogStatsEndpoint() {
        Golden.assertJson("actuator-catalogstats", http.getForObject("/actuator/catalogstats", String.class));
    }
}
