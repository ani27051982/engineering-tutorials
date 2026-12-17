package regression;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tutorials.springboot4.SpringBoot4TutorialApplication;
import com.tutorials.springboot4.versioning.NewBookRequest;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootVersion;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.core.SpringVersion;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;

import support.PricingServerExtension;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Named pins for behaviour that changed in Boot 4 / Framework 7 / Jackson 3, or that is easy to
 * break by accident. Each test name says what is pinned; the comment says why it matters.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
@SpringBootTest(classes = SpringBoot4TutorialApplication.class, webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
class BehaviourPinsTest {

    @Autowired
    private RestTestClient client;

    @Autowired
    private JsonMapper jsonMapper;

    /** Same dynamic properties as the other Boot tests (shared cached context). */
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PricingServerExtension.register(registry);
    }

    /** The versions this tutorial documents; a dependency bump makes this fail on purpose. */
    @Test
    void versionsAreBoot42AndFramework71() {
        assertThat(SpringBootVersion.getVersion()).startsWith("4.2.");
        assertThat(SpringVersion.getVersion()).startsWith("7.1.");
        assertThat(Runtime.version().feature()).isGreaterThanOrEqualTo(21);
    }

    /** Boot 4 removed @MockBean/@SpyBean; @MockitoBean from spring-test replaces them. */
    @Test
    void mockBeanIsGone() {
        assertThatThrownBy(() -> Class.forName("org.springframework.boot.test.mock.mockito.MockBean"))
                .isInstanceOf(ClassNotFoundException.class);
    }

    /** Boot's mapper is Jackson 3 (tools.jackson), not com.fasterxml.jackson.databind. */
    @Test
    void bootMapperIsJackson3() {
        assertThat(jsonMapper.getClass().getName()).startsWith("tools.jackson.");
    }

    /** Jackson 3 fails when a primitive record component is missing from the JSON. */
    @Test
    void missingPrimitiveFailsInJackson3() {
        assertThatThrownBy(() -> jsonMapper.readValue(
                "{\"isbn\":\"9781617294945\",\"title\":\"T\",\"authors\":[\"A\"],\"genre\":\"fiction\"}",
                NewBookRequest.class))
                .isInstanceOf(DatabindException.class);
    }

    /** Deprecated version 1.0: the Sunset header is an RFC 1123 date. */
    @Test
    void sunsetHeaderFormat() {
        client.get().uri("/api/books/1").exchange()
                .expectHeader().valueEquals("Sunset", "Wed, 30 Jun 2027 00:00:00 GMT");
    }

    /** Version 2.0 is not deprecated: no Deprecation or Sunset headers. */
    @Test
    void version2HasNoDeprecationHeaders() {
        client.get().uri("/api/books/1").header("API-Version", "2.0").exchange()
                .expectHeader().doesNotExist("Deprecation")
                .expectHeader().doesNotExist("Sunset");
    }

    /** A 1.0 POST to the 2.0-only endpoint: no handler matches the version, so 404 (not 400/405). */
    @Test
    void postWithVersion1IsNotFound() {
        client.post().uri("/api/books").contentType(MediaType.APPLICATION_JSON).body("{}").exchange()
                .expectStatus().isNotFound();
    }

    /** Problem responses use application/problem+json. */
    @Test
    void problemContentType() {
        client.get().uri("/api/books/999").exchange()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON);
    }

    /** spring.jackson.json.read.allow-trailing-comma reaches the MVC converter. */
    @Test
    void trailingCommaIsAccepted() {
        assertThat(jsonMapper.readTree("{\"a\":1,}").get("a").asInt()).isEqualTo(1);
    }

    /** Unknown request properties are ignored (Boot's default, unlike plain Jackson). */
    @Test
    void unknownPropertiesAreIgnored() {
        NewBookRequest request = jsonMapper.readValue(
                "{\"isbn\":\"1\",\"year\":1999,\"shelf\":\"B4\"}", NewBookRequest.class);
        assertThat(request.year()).isEqualTo(1999);
    }
}
