package regression;

import com.tutorials.springboot3.SpringBoot3TutorialApplication;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import support.FakePricingServer;
import support.Golden;

/**
 * Regression suite, part 1: real HTTP responses against golden JSON files, including every kind of
 * RFC 9457 problem document the app can produce. Seeded data (ids 1-4), read-only tests.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
@SpringBootTest(classes = SpringBoot3TutorialApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "catalog.seed=true")
class GoldenResponsesTest {

    private static final FakePricingServer PRICING = FakePricingServer.start();

    @DynamicPropertySource
    static void pricingUrl(DynamicPropertyRegistry registry) {
        registry.add("catalog.pricing.base-url", PRICING::baseUrl);
    }

    @AfterAll
    static void stopPricing() {
        PRICING.close();
    }

    @Autowired
    private TestRestTemplate http;

    private String json(HttpMethod method, String uri, String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return http.exchange(uri, method, new HttpEntity<>(body, headers), String.class).getBody();
    }

    @Test
    void listOfSeededBooks() {
        Golden.assertJson("books-list", http.getForObject("/api/books", String.class));
    }

    @Test
    void singleBook() {
        Golden.assertJson("book-1", http.getForObject("/api/books/1", String.class));
    }

    @Test
    void bookWithPrice() {
        Golden.assertJson("book-1-price", http.getForObject("/api/books/1/price", String.class));
    }

    @Test
    void notFoundProblem() {
        Golden.assertJson("problem-not-found", http.getForEntity("/api/books/404", String.class).getBody());
    }

    @Test
    void validationProblem() {
        Golden.assertJson("problem-validation", json(HttpMethod.POST, "/api/books",
                "{\"isbn\":\"12\",\"title\":\"\",\"author\":\"A\",\"publishedYear\":3000,\"copies\":1}"));
    }

    @Test
    void badChecksumProblem() {
        Golden.assertJson("problem-invalid-isbn", json(HttpMethod.POST, "/api/books",
                "{\"isbn\":\"978-0-13-475759-0\",\"title\":\"T\",\"author\":\"A\",\"publishedYear\":2000,\"copies\":1}"));
    }

    @Test
    void unknownUrlProblem() {
        Golden.assertJson("problem-no-resource", http.getForEntity("/api/nothing-here", String.class).getBody());
    }

    @Test
    void methodNotAllowedProblem() {
        Golden.assertJson("problem-method-not-allowed", json(HttpMethod.PUT, "/api/books", "{}"));
    }

    @Test
    void authorReport() {
        Golden.assertJson("report-authors", http.getForObject("/api/reports/authors", String.class));
    }

    @Test
    void aboutDocument() {
        String about = http.getForObject("/api/about", String.class)
                // The base URL contains the fake server's random port: mask it for a stable file.
                .replace(PRICING.baseUrl(), "http://127.0.0.1:<port>");
        Golden.assertJson("about", about);
    }
}
