package regression;

import com.tutorials.springmvc5.bootstrap.BookCatalogInitializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import support.EmbeddedTomcat;
import support.Golden;
import support.Http;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Golden-file regression tests: the exact bodies the API returns over HTTP, compared with the
 * files in {@code tests/regression/golden/}. Any change to field names, field order, error format
 * or CSV layout fails here first, which is the point: those are the API's contract with clients.
 *
 * <p>Only read-only or failing requests are used, so the seed data is never changed and the
 * outputs are deterministic. Run {@code make golden} after an intended change.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GoldenResponsesTest {

    private static EmbeddedTomcat server;
    private final Http http = new Http();

    @BeforeAll
    static void startServer() {
        server = EmbeddedTomcat.start(BookCatalogInitializer.class);
    }

    @AfterAll
    static void stopServer() {
        server.close();
    }

    @Test
    void bookList() {
        Golden.assertJson("books-list", http.get(server.url("/api/books")).getBody());
    }

    @Test
    void singleBook() {
        Golden.assertJson("book-1", http.get(server.url("/api/books/1")).getBody());
    }

    @Test
    void notFoundError() {
        Golden.assertJson("error-not-found", http.get(server.url("/api/books/99")).getBody());
    }

    @Test
    void validationError() {
        // Every rule broken at once; the ISBN is empty, so it breaks two rules (joined messages).
        ResponseEntity<String> response = http.send(HttpMethod.POST, server.url("/api/books"),
                "{\"title\":\"\",\"author\":\"\",\"isbn\":\"\",\"year\":3000}");
        assertThat(response.getStatusCodeValue()).isEqualTo(400);
        Golden.assertJson("error-validation", response.getBody());
    }

    @Test
    void csvExport() {
        Golden.assertMatches("books.csv", http.get(server.url("/api/books"), "text/csv").getBody());
    }

    @Test
    void functionalList() {
        Golden.assertJson("fn-books-limit-2", http.get(server.url("/fn/books?limit=2")).getBody());
    }

    @Test
    void shelfPath() {
        Golden.assertJson("shelf", http.get(server.url("/api/shelves/fiction/classics")).getBody());
    }

    @Test
    void stats() {
        Golden.assertJson("stats", http.get(server.url("/api/stats")).getBody());
    }
}
