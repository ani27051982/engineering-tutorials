package integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.tutorials.springboot4.SpringBoot4TutorialApplication;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;

import support.PricingServerExtension;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * The whole application on a random port, called over real HTTP with Boot 4's
 * {@link RestTestClient} support.
 *
 * <p>Boot 4: {@code @SpringBootTest} no longer brings a {@code TestRestTemplate} or {@code MockMvc}
 * by itself; {@link AutoConfigureRestTestClient} (module {@code spring-boot-resttestclient}) asks
 * for a {@code RestTestClient} bound to the running server.
 *
 * <p>{@link DirtiesContext}: this class adds a book, so its context (and in-memory database) is
 * thrown away afterwards and other classes start from the five seeded books again.
 *
 * <p>The tests live outside the application package, so {@code classes} names the
 * {@code @SpringBootApplication} explicitly instead of relying on the upward package search.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@SpringBootTest(classes = SpringBoot4TutorialApplication.class, webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ApplicationIntegrationTest {

    @Autowired
    private RestTestClient client;

    /** Points the pricing client at the fake server instead of the demo controller. */
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PricingServerExtension.register(registry);
    }

    /** No header: spring.mvc.apiversion.default = 1.0, which is deprecated, so the headers show. */
    @Test
    void defaultVersionIsV1WithDeprecationHeaders() {
        client.get().uri("/api/books/1").exchange()
                .expectStatus().isOk()
                .expectHeader().exists("Deprecation")
                .expectHeader().exists("Sunset")
                .expectBody().jsonPath("$.author").isEqualTo("Joshua Bloch");
    }

    /** API-Version: 2.0 picks the other handler; the @JacksonComponent writes the genre. */
    @Test
    void version2UsesTheJacksonComponent() {
        client.get().uri("/api/books/3").header("API-Version", "2.0").exchange()
                .expectStatus().isOk()
                .expectHeader().doesNotExist("Deprecation")
                .expectBody()
                .jsonPath("$.authors.length()").isEqualTo(4)
                .jsonPath("$.genre").isEqualTo("software");
    }

    /** A version not in spring.mvc.apiversion.supported is a 400 problem. */
    @Test
    void unsupportedVersionIsProblem400() {
        client.get().uri("/api/books").header("API-Version", "3.0").exchange()
                .expectStatus().isBadRequest()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON);
    }

    /** "1.0+" baseline: one handler for every version. */
    @Test
    void baselineVersionServesBoth() {
        client.get().uri("/api/books/count").header("API-Version", "2.0").exchange()
                .expectStatus().isOk().expectBody().jsonPath("$.count").exists();
        client.get().uri("/api/books/count").exchange()
                .expectStatus().isOk().expectBody().jsonPath("$.count").exists();
    }

    /** The genre query parameter goes through Spring's enum converter (upper case). */
    @Test
    void filterByGenre() {
        client.get().uri("/api/books?genre=FICTION").header("API-Version", "2.0").exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.length()").isEqualTo(2);
    }

    /** POST v2: validation passes, 201 with Location, the genre read case-insensitively. */
    @Test
    void createReturns201WithLocation() {
        String body = """
                {"isbn":"9781617294945","title":"Spring in Action","authors":["Craig Walls"],
                 "year":2022,"genre":"SoftWare",}
                """; // trailing comma: allowed by spring.jackson.json.read.allow-trailing-comma
        client.post().uri("/api/books").header("API-Version", "2.0")
                .contentType(MediaType.APPLICATION_JSON).body(body).exchange()
                .expectStatus().isCreated()
                .expectHeader().valueMatches("Location", ".*/api/books/\\d+")
                .expectBody().jsonPath("$.genre").isEqualTo("software");
    }

    /** An "&" inside a name is not the separator: the authors come back as they were sent. */
    @Test
    void authorNamesSurviveARoundTrip() {
        client.post().uri("/api/books").header("API-Version", "2.0")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"isbn\":\"9780000000019\",\"title\":\"T\",\"authors\":[\"AT&T Labs\",\"Ann Lee\"],"
                        + "\"year\":2020,\"genre\":\"history\"}").exchange()
                .expectStatus().isCreated()
                .expectBody()
                .jsonPath("$.authors.length()").isEqualTo(2)
                .jsonPath("$.authors[0]").isEqualTo("AT&T Labs")
                .jsonPath("$.authors[1]").isEqualTo("Ann Lee");
    }

    /** Text that the table cannot hold, or an author that is no name, is the client's mistake: 400, not 500 or "null". */
    @ParameterizedTest
    @ValueSource(strings = {
            "\"title\":\"%s\",\"authors\":[\"A\"]",
            "\"title\":\"T\",\"subtitle\":\"%s\",\"authors\":[\"A\"]",
            "\"title\":\"T\",\"authors\":[\"%s\"]",
            "\"title\":\"T\",\"authors\":[\"A\",null]",
            "\"title\":\"T\",\"authors\":[\"A\",\" \"]",
            "\"title\":\"T\",\"authors\":[\"Smith & Jones\"]"})
    void textThatCannotBeStoredIsProblem400(String fields) {
        client.post().uri("/api/books").header("API-Version", "2.0")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"isbn\":\"9780000000026\",\"year\":2020,\"genre\":\"history\"," + fields.formatted("x".repeat(256)) + "}")
                .exchange()
                .expectStatus().isBadRequest()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON);
    }

    /** Eight clients post one ISBN at once: one book, and the same 400 for everybody else as for a plain duplicate. */
    @Test
    void simultaneousRequestsForOneIsbnCreateOneBook() throws Exception {
        try (ExecutorService clients = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int round = 0; round < 5; round++) {
                String body = "{\"isbn\":\"978000000010" + round + "\",\"title\":\"Raced\",\"authors\":[\"A\"],"
                        + "\"year\":2020,\"genre\":\"history\"}";
                List<Callable<Integer>> calls = Collections.nCopies(8, () -> client.post().uri("/api/books")
                        .header("API-Version", "2.0").contentType(MediaType.APPLICATION_JSON).body(body).exchange()
                        .returnResult(String.class).getStatus().value());

                List<Integer> statuses = new ArrayList<>();
                for (Future<Integer> answer : clients.invokeAll(calls)) {
                    statuses.add(answer.get());
                }

                assertThat(statuses).containsExactlyInAnyOrder(201, 400, 400, 400, 400, 400, 400, 400);
            }
        }
    }

    /** Bean Validation failure: Boot's problem-details support answers 400 application/problem+json. */
    @Test
    void invalidBodyIsProblem400() {
        client.post().uri("/api/books").header("API-Version", "2.0")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"isbn\":\"12\",\"title\":\"\",\"authors\":[],\"genre\":\"fiction\"}").exchange()
                .expectStatus().isBadRequest()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.title").isEqualTo("Bad Request");
    }

    /** ErrorResponseException subclasses render their own ProblemDetail, including properties. */
    @Test
    void unknownBookIsProblem404WithProperty() {
        client.get().uri("/api/books/999").header("API-Version", "2.0").exchange()
                .expectStatus().isNotFound()
                .expectBody()
                .jsonPath("$.title").isEqualTo("Book not found")
                .jsonPath("$.bookId").isEqualTo(999);
    }

    /** @ConfigurationProperties record: values from application.yml, Optional motto empty. */
    @Test
    void aboutShowsBoundProperties() {
        String json = client.get().uri("/api/about").exchange()
                .expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody();
        assertThat(json).contains("\"name\":\"City Library\"", "\"motto\":\"none\"", "\"priceCacheTtl\":\"PT10M\"");
    }
}
