package regression;

import com.tutorials.springmvc6.bootstrap.BookCatalogInitializer;
import com.tutorials.springmvc6.observability.RecentRequests;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.web.client.RestClient;
import support.EmbeddedTomcat;
import support.Golden;
import support.Http;
import support.Waits;

/**
 * Golden-file regression tests: exact response bodies over real HTTP, compared with
 * {@code tests/regression/golden/*}. The problem-detail files are the most valuable ones: they
 * pin the error contract ({@code type}, {@code title}, {@code instance}, extension members) that
 * clients branch on, and they change between Spring 6 and 7 (see spring-mvc-7).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GoldenResponsesTest {

    private static EmbeddedTomcat server;
    private static Http http;

    @BeforeAll
    static void start() {
        server = EmbeddedTomcat.start(BookCatalogInitializer.class);
        http = new Http(server.url(""));
    }

    @AfterAll
    static void stop() {
        server.close();
    }

    @Test
    void bookList() {
        Golden.assertJson("books-list", http.get("/api/books").getBody());
    }

    @Test
    void notFoundProblem() {
        Golden.assertJson("problem-not-found", http.get("/api/books/99").getBody());
    }

    @Test
    void bodyValidationProblem() {
        Golden.assertJson("problem-body-validation", http.send(HttpMethod.POST, "/api/books",
                "{\"title\":\"\",\"author\":\"\",\"isbn\":\"\",\"year\":3000}").getBody());
    }

    @Test
    void methodValidationProblem() {
        Golden.assertJson("problem-method-validation", http.get("/api/books?limit=500").getBody());
    }

    @Test
    void duplicateIsbnProblem() {
        Golden.assertJson("problem-duplicate-isbn", http.send(HttpMethod.POST, "/api/books",
                "{\"title\":\"Copy\",\"author\":\"X\",\"isbn\":\"9780321349606\",\"year\":2006}").getBody());
    }

    @Test
    void typeMismatchProblemFromTheBaseClass() {
        // Not handled by our own code at all: ResponseEntityExceptionHandler's default.
        Golden.assertJson("problem-type-mismatch", http.get("/api/books/abc").getBody());
    }

    @Test
    void coverNotFoundProblemFromErrorResponseException() {
        Golden.assertJson("problem-cover-not-found", http.get("/api/books/3/cover").getBody());
    }

    @Test
    void searchWithRecordBinding() {
        Golden.assertJson("search-sorted-by-title", http.get("/api/books/search?years.from=2000&sort=TITLE").getBody());
    }

    @Test
    void catalogSummary() {
        Golden.assertJson("catalog-summary", http.get("/api/catalog/summary").getBody());
    }

    @Test
    void htmlFragments() {
        String html = RestClient.create(server.url("")).get().uri("/ui/books")
                .header("HX-Request", "true").retrieve().body(String.class);
        Golden.assertMatches("fragments.html", html);
    }

    /**
     * Also guards the two-context pitfall: the /ops endpoint (web context) must read the
     * handler of the root context, the one the observation filter feeds.
     */
    @Test
    void observedRequests() {
        RecentRequests recent = server.rootContext().getBean(RecentRequests.class);
        recent.clear();
        http.get("/api/books/1");
        http.get("/api/books/search?q=bloch");
        http.send(HttpMethod.POST, "/api/books", "{}");
        // An observation stops after the response is sent; give the last one a moment to land.
        Waits.until(() -> recent.snapshot().size() == 3);
        Golden.assertJson("observed-requests", http.get("/ops/requests").getBody());
    }
}
