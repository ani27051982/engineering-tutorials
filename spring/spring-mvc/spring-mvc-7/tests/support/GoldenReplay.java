package support;

import com.tutorials.springmvc7.versioning.ApiVersions;

import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;

/**
 * Replays the read-only requests of {@code GoldenResponsesTest} against a server started with
 * another store, comparing with the SAME golden files: switching from the in-memory map to
 * JDBC or JPA must not change a single byte the client receives.
 *
 * @author Animesh Kumar Dubey
 */
public final class GoldenReplay {

    private GoldenReplay() {
    }

    /**
     * The read-only golden files of {@code GoldenResponsesTest}, replayed on another store. Used by
     * {@code DatabaseRegressionTest} (H2) and {@code RealDatabaseTest} (a real server).
     *
     * @param server a freshly started server (five seed books)
     */
    public static void assertReadOnlyResponses(CatalogServer server) {
        Golden.assertJson("books-v1", get(server, "/api/books", "1.0"));
        Golden.assertJson("books-v2", get(server, "/api/books", "2.0"));
        Golden.assertJson("book-3-v2", get(server, "/api/books/3", "2.0"));
        Golden.assertJson("problem-not-found", get(server, "/api/books/99", "2.0"));
        Golden.assertJson("stats", get(server, "/api/ops/stats", "2.0"));
        Golden.assertJson("search-software-after-2000", server.client().method(HttpMethod.QUERY).uri("/api/search")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"genre\":\"software\",\"publishedAfter\":2000,\"limit\":5}")
                .exchange().expectBody(String.class).returnResult().getResponseBody());
        Golden.assertMatches("books.csv", get(server, "/api/export/csv", "2.0"));
        Golden.assertMatches("books.md", get(server, "/api/export/markdown", "2.0"));
    }

    private static String get(CatalogServer server, String path, String version) {
        return server.client().get().uri(path).header(ApiVersions.HEADER, version).exchange()
                .expectBody(String.class).returnResult().getResponseBody();
    }
}
