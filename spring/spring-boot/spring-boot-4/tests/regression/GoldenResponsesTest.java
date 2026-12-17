package regression;

import com.tutorials.springboot4.SpringBoot4TutorialApplication;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;

import support.Golden;
import support.PricingServerExtension;

/**
 * Golden-file regression tests: full JSON responses compared with files in
 * {@code tests/regression/golden/}. Any change in field names, order, null handling, number or
 * date formats, or problem-detail layout shows up as a diff.
 *
 * <p>Update the files on purpose with {@code make golden} ({@code -Dgolden.update=true}) and
 * review the diff before committing.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
@SpringBootTest(classes = SpringBoot4TutorialApplication.class, webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
class GoldenResponsesTest {

    @Autowired
    private RestTestClient client;

    /** Same dynamic properties as the integration tests, so the cached context is shared. */
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PricingServerExtension.register(registry);
    }

    /** Every test starts with a healthy fake pricing server. */
    @BeforeEach
    void reset() {
        PricingServerExtension.server().reset();
    }

    /** GET with an optional version header; returns the body whatever the status. */
    private String get(String uri, String version) {
        var spec = client.get().uri(uri);
        if (version != null) {
            spec = spec.header("API-Version", version);
        }
        return spec.exchange().expectBody(String.class).returnResult().getResponseBody();
    }

    /** The v1 list: flat, single author, no ISBN. */
    @Test
    void booksV1() {
        Golden.assertJson("books-v1", get("/api/books", null));
    }

    /** The v2 list: authors array, lower-case genre, explicit null subtitles. */
    @Test
    void booksV2() {
        Golden.assertJson("books-v2", get("/api/books", "2.0"));
    }

    /** One v2 book with four authors and a subtitle. */
    @Test
    void book3V2() {
        Golden.assertJson("book-3-v2", get("/api/books/3", "2.0"));
    }

    /** ErrorResponseException problem with a custom property, in declaration order. */
    @Test
    void problemNotFound() {
        Golden.assertJson("problem-not-found", get("/api/books/999", "2.0"));
    }

    /** Framework's own problem for an unsupported version. */
    @Test
    void problemUnsupportedVersion() {
        Golden.assertJson("problem-unsupported-version", get("/api/books", "3.0"));
    }

    /** Bean Validation failure rendered by Boot's problem-details handler. */
    @Test
    void problemValidation() {
        String body = client.post().uri("/api/books").header("API-Version", "2.0")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"isbn\":\"12\",\"title\":\" \",\"authors\":[\"A\"],\"year\":2000,\"genre\":\"fiction\"}")
                .exchange().expectBody(String.class).returnResult().getResponseBody();
        Golden.assertJson("problem-validation", body);
    }

    /** Bound @ConfigurationProperties as the about endpoint shows them (versions included). */
    @Test
    void about() {
        Golden.assertJson("about", get("/api/about", null));
    }

    /** A priced book: BigDecimal written as a JSON number. */
    @Test
    void price() {
        Golden.assertJson("price-1", get("/api/books/1/price", null));
    }

    /** The custom health component on its own. */
    @Test
    void catalogHealth() {
        Golden.assertJson("health-catalog", get("/actuator/health/catalog", null));
    }
}
