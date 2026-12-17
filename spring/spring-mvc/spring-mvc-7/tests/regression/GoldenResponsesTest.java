package regression;

import com.tutorials.springmvc7.versioning.ApiVersions;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient;

import support.CatalogServer;
import support.Golden;

/**
 * Golden-file regression tests: the exact bytes clients receive for the main responses,
 * compared with {@code tests/regression/golden/}.
 *
 * <p>Any change in field names, field order, null handling, date format, enum spelling or
 * problem structure shows up as a diff. Intended changes are accepted with {@code make golden}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GoldenResponsesTest {

    private static CatalogServer server;

    @BeforeAll
    static void start() {
        server = CatalogServer.start();
    }

    @AfterAll
    static void stop() {
        server.close();
    }

    /** GET with the version header, body as a String. */
    private static String get(String path, String version) {
        return server.client().get().uri(path).header(ApiVersions.HEADER, version).exchange()
                .expectBody(String.class).returnResult().getResponseBody();
    }

    /** The 1.0 list: flat shape, one author string. */
    @Test
    void booksListV1() {
        Golden.assertJson("books-v1", get("/api/books", "1.0"));
    }

    /** The 2.0 list: authors array, subtitle (null when absent), lower-case genre, ISO date. */
    @Test
    void booksListV2() {
        Golden.assertJson("books-v2", get("/api/books", "2.0"));
    }

    /** One book with four authors and a subtitle, 2.0 shape. */
    @Test
    void bookV2WithManyAuthors() {
        Golden.assertJson("book-3-v2", get("/api/books/3", "2.0"));
    }

    /** 404 problem: type, title, status, detail, instance and the bookId extension. */
    @Test
    void problemBookNotFound() {
        Golden.assertJson("problem-not-found", get("/api/books/99", "2.0"));
    }

    /** 400 problem produced by Spring itself for an unsupported API version. */
    @Test
    void problemUnsupportedVersion() {
        Golden.assertJson("problem-unsupported-version", get("/api/books/1", "3.0"));
    }

    /** Generic 500 problem for an unhandled exception (no message leaked). */
    @Test
    void problemUnhandledException() {
        Golden.assertJson("problem-unhandled", get("/api/ops/boom", "2.0"));
    }

    /** The QUERY search result. */
    @Test
    void searchResult() {
        String body = server.client().method(HttpMethod.QUERY).uri("/api/search")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"genre\":\"software\",\"publishedAfter\":2000,\"limit\":5}")
                .exchange().expectBody(String.class).returnResult().getResponseBody();
        Golden.assertJson("search-software-after-2000", body);
    }

    /** Statistics: map keys use the lower-case genre names too. */
    @Test
    void stats() {
        Golden.assertJson("stats", get("/api/ops/stats", "2.0"));
    }

    /** CSV export, byte for byte. */
    @Test
    void csvExport() {
        Golden.assertMatches("books.csv", text("/api/export/csv"));
    }

    /** Markdown export, byte for byte. */
    @Test
    void markdownExport() {
        Golden.assertMatches("books.md", text("/api/export/markdown"));
    }

    /** GET returning the raw text body. */
    private static String text(String path) {
        RestTestClient client = server.client();
        return client.get().uri(path).exchange().expectBody(String.class).returnResult().getResponseBody();
    }
}
