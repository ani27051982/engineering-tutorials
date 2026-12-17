package regression;

import com.tutorials.springboot2.SpringBoot2TutorialApplication;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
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
 * Regression suite, part 2: named tests for behaviour that is easy to break by accident.
 * Each test name says what it guards. Every test uses its own ISBNs, so they are independent.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
@SpringBootTest(classes = SpringBoot2TutorialApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BehaviourPinsTest {

    @Autowired
    private TestRestTemplate http;

    @Autowired
    private Environment environment;

    @Test
    void listIsSortedByTitleNotByInsertionOrder() {
        http.postForEntity("/api/books", SampleBooks.book(SampleBooks.isbn13("979200000001"), "Zulu", "Sorter"), JsonNode.class);
        http.postForEntity("/api/books", SampleBooks.book(SampleBooks.isbn13("979200000002"), "Alpha", "Sorter"), JsonNode.class);

        JsonNode list = http.getForObject("/api/books?author=Sorter", JsonNode.class);

        assertThat(list.get(0).get("title").asText()).isEqualTo("Alpha");
        assertThat(list.get(1).get("title").asText()).isEqualTo("Zulu");
    }

    @Test
    void hyphenatedAndPlainIsbnAreTheSameBook() {
        String plain = SampleBooks.isbn13("979200000003");
        String hyphenated = plain.substring(0, 3) + "-" + plain.substring(3, 8) + "-" + plain.substring(8);
        http.postForEntity("/api/books", SampleBooks.book(plain, "Once", "Dup"), JsonNode.class);

        ResponseEntity<JsonNode> second = http.postForEntity("/api/books", SampleBooks.book(hyphenated, "Twice", "Dup"), JsonNode.class);

        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void errorBodiesNeverLeakStackTracesOrExceptionClasses() {
        String body = http.getForEntity("/api/books/123456", String.class).getBody();

        assertThat(body).doesNotContain("Exception", "trace", "at com.");
    }

    @Test
    void unknownJsonPropertiesAreIgnoredNotRejected() {
        // Boot's ObjectMapper disables FAIL_ON_UNKNOWN_PROPERTIES; clients sending extra fields must keep working.
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        String body = "{\"isbn\":\"" + SampleBooks.isbn13("979200000004") + "\",\"title\":\"Extra\",\"author\":\"A\","
                + "\"publishedYear\":2020,\"copies\":1,\"colour\":\"blue\"}";

        ResponseEntity<JsonNode> response = http.postForEntity("/api/books", new HttpEntity<>(body, headers), JsonNode.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }

    @Test
    void autoConfigurationIsRegisteredInTheImportsFileNotSpringFactories() throws IOException {
        // Boot 3 ignores the EnableAutoConfiguration key in spring.factories; keeping the 2.7 file makes upgrading painless.
        try (InputStream in = getClass().getResourceAsStream(
                "/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports")) {
            assertThat(in).isNotNull();
            assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8))
                    .contains("com.tutorials.springboot2.autoconfig.IsbnAutoConfiguration");
        }
        // Boot's own jars still ship spring.factories (for other keys), so check that none lists our class.
        java.util.Enumeration<java.net.URL> factories = getClass().getClassLoader().getResources("META-INF/spring.factories");
        while (factories.hasMoreElements()) {
            try (InputStream in = factories.nextElement().openStream()) {
                assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8)).doesNotContain("IsbnAutoConfiguration");
            }
        }
    }

    @Test
    void infoPropertiesStayPublishedAfterTheBoot26DefaultChange() {
        JsonNode info = http.getForObject("/actuator/info", JsonNode.class);
        assertThat(info.at("/app/name").asText()).isEqualTo("Book catalogue");
    }

    @Test
    void openInViewStaysDisabled() {
        assertThat(environment.getProperty("spring.jpa.open-in-view")).isEqualTo("false");
    }
}
