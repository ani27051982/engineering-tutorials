package integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.tutorials.springmvc7.versioning.ApiVersions;
import com.tutorials.springmvc7.versioning.BookV2;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;

import support.CatalogServer;

/**
 * The whole application on a real Tomcat 11, exercised over HTTP with {@code RestTestClient}.
 *
 * <p>Unlike the unit tests this goes through the Servlet container, the
 * {@code WebApplicationInitializer}, both Spring contexts and {@code WebConfig}: if a feature is
 * configured wrongly in the real application, these tests notice.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ServletStackIntegrationTest {

    private static CatalogServer server;

    @BeforeAll
    static void start() {
        server = CatalogServer.start();
    }

    @AfterAll
    static void stop() {
        server.close();
    }

    /** The configured header-based versioning works end to end. */
    @Test
    void versionHeaderSelectsRepresentation() {
        server.client().get().uri("/api/books/2").header(ApiVersions.HEADER, "2.0").exchange()
                .expectStatus().isOk()
                .expectBody(BookV2.class)
                .value(book -> assertThat(book.subtitle()).isEqualTo("A Handbook of Agile Software Craftsmanship"));
    }

    /** POST (2.0 only) creates a book: 201, Location header, frozen "today". */
    @Test
    void createBookReturns201WithLocation() {
        server.client().post().uri("/api/books").header(ApiVersions.HEADER, "2.0")
                .contentType(MediaType.APPLICATION_JSON)
                .body("""
                        {"isbn":"9781492078005","title":"Learning Spring Boot 3.0","authors":["Greg L. Turnquist"],
                         "year":2022,"genre":"SOFTWARE"}""")
                .exchange()
                .expectStatus().isCreated()
                .expectHeader().valueMatches("Location", "/api/books/\\d+")
                .expectBody()
                .jsonPath("$.addedOn").isEqualTo(CatalogServer.TODAY)
                .jsonPath("$.genre").isEqualTo("software");
    }

    /** Business-rule violations come back as 400 problem+json from the advice. */
    @Test
    void invalidBookIs400Problem() {
        server.client().post().uri("/api/books").header(ApiVersions.HEADER, "2.0")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"isbn\":\"12\",\"title\":\"T\",\"authors\":[\"A\"],\"year\":2000,\"genre\":\"fiction\"}")
                .exchange()
                .expectStatus().isBadRequest()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.detail").isEqualTo("isbn must be exactly 13 digits");
    }

    /** Tomcat passes the non-standard QUERY method through to the DispatcherServlet. */
    @Test
    void queryMethodWorksThroughTomcat() {
        server.client().method(HttpMethod.QUERY).uri("/api/search")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"author\":\"austen\"}")
                .exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.books[0].isbn").isEqualTo("9780141439518");
    }

    /** Exporters registered by the BeanRegistrar are reachable over HTTP with their content type. */
    @Test
    void exportUsesRegistrarBeans() {
        server.client().get().uri("/api/export").exchange()
                .expectStatus().isOk()
                .expectBody().json("{\"formats\":[\"csv\",\"markdown\"]}");
        server.client().get().uri("/api/export/csv").exchange()
                .expectStatus().isOk()
                .expectHeader().contentType("text/csv;charset=UTF-8");
    }

    /** Unhandled exceptions become a generic 500 problem (7.1) without the secret message. */
    @Test
    void unhandledExceptionIsGeneric500Problem() {
        server.client().get().uri("/api/ops/boom").exchange()
                .expectStatus().isEqualTo(500)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody(String.class)
                .value(body -> assertThat(body).doesNotContain("hunter2").contains("\"status\":500"));
    }

    /** The ErrorResponse.Interceptor from WebConfig fills "instance" with the request path. */
    @Test
    void problemInstanceIsRequestPath() {
        server.client().get().uri("/api/books/404?debug=true").exchange()
                .expectStatus().isNotFound()
                .expectBody().jsonPath("$.instance").isEqualTo("/api/books/404");
    }

    /** Retries happen inside one HTTP request: two warehouse failures are invisible to the client. */
    @Test
    void stockRequestSurvivesTransientWarehouseFailures() {
        server.warehouse().reset();
        server.warehouse().failNextCalls(2);

        server.client().get().uri("/api/books/4/stock").exchange()
                .expectStatus().isOk()
                .expectBody().json("{\"bookId\":4,\"copies\":8}");
        assertThat(server.warehouse().calls()).isEqualTo(3);
    }
}
