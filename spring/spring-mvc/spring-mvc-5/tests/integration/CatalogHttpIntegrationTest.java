package integration;

import com.tutorials.springmvc5.bootstrap.BookCatalogInitializer;
import com.tutorials.springmvc5.catalog.BookService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import support.EmbeddedTomcat;
import support.Http;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Integration tests over real HTTP: an embedded Tomcat boots {@link BookCatalogInitializer}
 * (root context + DispatcherServlet + filters) on a random port, and the tests talk to it with
 * a {@code RestTemplate}. This is the closest thing to "deploy the WAR and curl it".
 *
 * <p>One server for the whole class (started in {@code @BeforeAll}) keeps the suite fast; tests
 * that add books use their own ISBNs so they do not depend on each other's order.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class CatalogHttpIntegrationTest {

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
    void initializerCreatesTheRootContextWithTheService() {
        // The root context (CatalogConfig) is reachable through the ServletContext.
        assertThat(server.rootContext().getBean(BookService.class)).isNotNull();
    }

    @Test
    void listsTheSeedBooksAsJson() {
        ResponseEntity<String> response = http.get(server.url("/api/books"));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getContentType().toString()).startsWith("application/json");
        assertThat(response.getBody()).contains("Effective Java", "Java Concurrency in Practice", "Spring in Action");
    }

    @Test
    void fullCrudRoundTrip() {
        String json = "{\"title\":\"Clean Code\",\"author\":\"Robert C. Martin\",\"isbn\":\"978-0-13-235088-4\",\"year\":2008}";
        ResponseEntity<String> created = http.send(HttpMethod.POST, server.url("/api/books"), json);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String location = created.getHeaders().getLocation().toString();
        assertThat(location).startsWith(server.url("/api/books/"));

        // Read it back from the Location header.
        assertThat(http.get(location).getBody()).contains("\"isbn\":\"9780132350884\"");

        // Replace it, then delete it, then it is gone.
        String changed = json.replace("Clean Code", "Clean Code (2nd printing)");
        assertThat(http.send(HttpMethod.PUT, location, changed).getBody()).contains("2nd printing");
        assertThat(http.delete(location).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(http.get(location).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void duplicateIsbnIsAConflictOverHttp() {
        String json = "{\"title\":\"Copy\",\"author\":\"Someone\",\"isbn\":\"9780134685991\",\"year\":2018}";
        ResponseEntity<String> response = http.send(HttpMethod.POST, server.url("/api/books"), json);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).contains("already exists");
    }

    @Test
    void csvIsServedForTheAcceptHeaderAndForTheFormatParameter() {
        ResponseEntity<String> byHeader = http.get(server.url("/api/books"), "text/csv");
        assertThat(byHeader.getHeaders().getContentType().toString()).startsWith("text/csv");
        assertThat(byHeader.getBody()).startsWith("id,title,author,isbn,year\n");

        ResponseEntity<String> byParameter = http.get(server.url("/api/books?format=csv"), "*/*");
        assertThat(byParameter.getBody()).isEqualTo(byHeader.getBody());
    }

    @Test
    void errorsAreJsonEvenWhenTheClientAskedForAnotherFormat() {
        // ApiError has no CSV or HTML form: the handler must name JSON itself, or the 404 becomes a 500.
        for (ResponseEntity<String> error : Arrays.asList(
                http.get(server.url("/api/books/99?format=csv"), "*/*"),
                http.get(server.url("/api/books/99"), "text/html"))) {
            assertThat(error.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(error.getBody()).contains("\"message\":\"No book with id 99\"");
        }
        ResponseEntity<String> badLimit = http.get(server.url("/api/books?limit=0"), "text/csv");
        assertThat(badLimit.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(badLimit.getBody()).contains("\"message\":\"limit must be between 1 and 100\"");
    }

    @Test
    void functionalRoutesRunNextToAnnotatedControllers() {
        ResponseEntity<String> response = http.get(server.url("/fn/books/2"));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getFirst("X-Handled-By")).isEqualTo("router-function");
        assertThat(response.getBody()).contains("Brian Goetz");
    }

    @Test
    void functionalRouteErrorsUseOnError() {
        assertThat(http.get(server.url("/fn/books/404")).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(http.get(server.url("/fn/books?limit=0")).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void pathPatternCaptureWorksInTheRealServer() {
        assertThat(http.get(server.url("/api/shelves/science/physics")).getBody())
                .contains("\"segments\":[\"science\",\"physics\"]");
    }

    @Test
    void characterEncodingFilterSendsUtf8() {
        String json = "{\"title\":\"Les Misérables\",\"author\":\"Victor Hugo\",\"isbn\":\"9780140444308\",\"year\":1862}";
        ResponseEntity<String> created = http.send(HttpMethod.POST, server.url("/api/books"), json);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody()).contains("Les Misérables");
    }
}
