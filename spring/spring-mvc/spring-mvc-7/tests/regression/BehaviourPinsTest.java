package regression;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;

import com.tutorials.springmvc7.catalog.Book;
import com.tutorials.springmvc7.catalog.Genre;
import com.tutorials.springmvc7.jackson3.CatalogJson;
import com.tutorials.springmvc7.versioning.ApiVersions;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import support.CatalogServer;

/**
 * Named regression tests: each pins one behaviour that is easy to break by accident, and the
 * method name says what it guards.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BehaviourPinsTest {

    private static CatalogServer server;

    @BeforeAll
    static void start() {
        server = CatalogServer.start();
    }

    @AfterAll
    static void stop() {
        server.close();
    }

    /** Old clients send no header; they must keep getting 1.0, not a 400 or the 2.0 shape. */
    @Test
    void requestsWithoutVersionHeaderStillGetVersion1() {
        server.client().get().uri("/api/books/1").exchange()
                .expectStatus().isOk()
                .expectHeader().exists("Deprecation")
                .expectBody().jsonPath("$.author").isEqualTo("Joshua Bloch");
    }

    /**
     * Creating books is a 2.0 feature: a 1.0 POST must not silently create anything. Version 1.0
     * is supported (GET mappings declare it), but no POST mapping matches it, so no handler is
     * found: 404, not 400 (400 is for versions no mapping declares at all) and not 405.
     */
    @Test
    void postWithVersion1IsRejected() {
        server.client().post().uri("/api/books").header(ApiVersions.HEADER, "1.0")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"isbn\":\"9780000000002\",\"title\":\"T\",\"authors\":[\"A\"],\"year\":2000,\"genre\":\"fiction\"}")
                .exchange()
                .expectStatus().isNotFound();
        server.client().get().uri("/api/books/count").exchange()
                .expectBody().jsonPath("$.count").isEqualTo(5);
    }

    /** Jackson 3 defaults: ISO dates, not numeric timestamps (Jackson 2's default). */
    @Test
    void datesAreIsoStringsNotTimestamps() {
        server.client().get().uri("/api/books/1").header(ApiVersions.HEADER, "2.0").exchange()
                .expectBody().jsonPath("$.addedOn").isEqualTo("2024-01-10");
    }

    /** A missing subtitle is written as JSON null (the field stays in the contract). */
    @Test
    void absentSubtitleIsSerialisedAsNull() {
        String json = CatalogJson.mapper().writeValueAsString(com.tutorials.springmvc7.versioning.BookV2.from(
                new Book(1, "9780134685991", "T", null, "A", 2000, Genre.FICTION, LocalDate.of(2024, 1, 1))));
        assertThat(json).contains("\"subtitle\":null");
    }

    /** Record components keep declaration order in JSON (golden files and clients rely on it). */
    @Test
    void recordPropertyOrderIsDeclarationOrder() {
        String json = CatalogJson.mapper().writeValueAsString(com.tutorials.springmvc7.versioning.BookV1.from(
                new Book(1, "9780134685991", "Title", null, "Author", 2000, Genre.FICTION, LocalDate.of(2024, 1, 1))));
        assertThat(json).isEqualTo("{\"id\":1,\"title\":\"Title\",\"author\":\"Author\",\"year\":2000}");
    }

    /** Spring 7.1 no longer sets problem "instance"; our interceptor must keep doing it. */
    @Test
    void problemInstanceIsStillFilledIn() {
        server.client().get().uri("/api/export/pdf").exchange()
                .expectStatus().isNotFound()
                .expectBody().jsonPath("$.instance").isEqualTo("/api/export/pdf");
    }

    /** Retries exhausted: 502 problem, and exactly 1 + max-retries (3) warehouse calls. */
    @Test
    void exhaustedRetriesGive502AfterFourAttempts() {
        server.warehouse().reset();
        server.warehouse().failNextCalls(100);
        server.client().get().uri("/api/books/1/stock").exchange()
                .expectStatus().isEqualTo(502)
                .expectBody().jsonPath("$.type").isEqualTo("https://catalog.example.com/problems/warehouse-unavailable");
        assertThat(server.warehouse().calls()).isEqualTo(4);
        server.warehouse().reset();
    }

    /**
     * Problem details are flat RFC 9457 JSON: extension members at the top level, no nulls.
     * Breaks if the converter is created from a finished JsonMapper instead of a builder.
     */
    @Test
    void problemDetailsAreFlatWithoutNulls() {
        server.client().get().uri("/api/books/77").header(ApiVersions.HEADER, "2.0").exchange()
                .expectStatus().isNotFound()
                .expectBody()
                .jsonPath("$.bookId").isEqualTo(77)
                .jsonPath("$.properties").doesNotExist();
        server.client().get().uri("/api/ops/boom").exchange()
                .expectBody().jsonPath("$.detail").doesNotExist();
    }

    /** Unknown JSON fields are tolerated (FAIL_ON_UNKNOWN_PROPERTIES off). */
    @Test
    void unknownRequestFieldsAreIgnored() {
        server.client().method(org.springframework.http.HttpMethod.QUERY).uri("/api/search")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"genre\":\"history\",\"sortBy\":\"title\"}")
                .exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.count").isEqualTo(0);
    }

    /** An unknown genre is a 400 problem, not a 500. */
    @Test
    void unknownGenreIsBadRequestProblem() {
        server.client().method(org.springframework.http.HttpMethod.QUERY).uri("/api/search")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"genre\":\"poetry\"}")
                .exchange()
                .expectStatus().isBadRequest()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON);
    }
}
