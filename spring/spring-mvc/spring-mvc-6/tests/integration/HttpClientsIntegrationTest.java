package integration;

import com.sun.net.httpserver.HttpServer;
import com.tutorials.springmvc6.bootstrap.BookCatalogInitializer;
import com.tutorials.springmvc6.catalog.Book;
import com.tutorials.springmvc6.httpinterface.BookClient;
import com.tutorials.springmvc6.httpinterface.CatalogApi;
import com.tutorials.springmvc6.httpinterface.HttpInterfaceClients;
import com.tutorials.springmvc6.problem.ProblemTypes;
import com.tutorials.springmvc6.rest.BookRequest;
import com.tutorials.springmvc6.restclient.BookRestClient;
import com.tutorials.springmvc6.restclient.CatalogProblemException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.HttpClientErrorException;
import support.EmbeddedTomcat;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Integration tests for the client-side features against the real server: HTTP interface
 * proxies ({@code @HttpExchange} + {@code HttpServiceProxyFactory}) and the hand-written
 * {@code RestClient} client, both talking to an embedded Tomcat booted by the real initializer.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpClientsIntegrationTest {

    private static EmbeddedTomcat server;

    @BeforeAll
    static void start() {
        server = EmbeddedTomcat.start(BookCatalogInitializer.class);
    }

    @AfterAll
    static void stop() {
        server.close();
    }

    @Test
    void httpInterfaceClientDoesCrudAgainstTheAnnotatedController() {
        BookClient client = HttpInterfaceClients.create(BookClient.class, server.url(""));
        ResponseEntity<Book> created = client.create(new BookRequest("Refactoring", "Martin Fowler", "9780134757599", 2018));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long id = created.getBody().id();
        assertThat(client.get(id).title()).isEqualTo("Refactoring");
        assertThat(client.list("fowler")).extracting(Book::id).containsExactly(id);
        client.delete(id);
        // A plain return type turns error statuses into RestClientResponseException subclasses.
        assertThatThrownBy(() -> client.get(id)).isInstanceOf(HttpClientErrorException.NotFound.class);
    }

    @Test
    void sameInterfaceServesAndCallsTheCatalogApi() {
        CatalogApi api = HttpInterfaceClients.create(CatalogApi.class, server.url(""));
        assertThat(api.summary().oldestYear()).isEqualTo(2006);
        assertThat(api.titles("goetz")).containsExactly("Java Concurrency in Practice");
    }

    @Test
    void restClientExchangeTurns404IntoEmptyOptional() {
        BookRestClient client = new BookRestClient(server.url(""));
        assertThat(client.find(1)).map(Book::title).contains("Effective Java");
        assertThat(client.find(404)).isEmpty();
    }

    @Test
    void restClientDecodesTheProblemDetailOfAFailedRequest() {
        BookRestClient client = new BookRestClient(server.url(""));
        assertThatThrownBy(() -> client.create(new BookRequest("Copy", "Someone", "9780134685991", 2018)))
                .isInstanceOfSatisfying(CatalogProblemException.class, ex -> {
                    assertThat(ex.problem().getStatus()).isEqualTo(409);
                    assertThat(ex.problem().getType()).isEqualTo(ProblemTypes.DUPLICATE_ISBN);
                    // Custom properties survive the round trip thanks to Spring's Jackson mix-in.
                    assertThat(ex.problem().getProperties()).containsEntry("isbn", "9780134685991");
                });
    }

    /** An outage is not an answer to "does this book exist?": only a 404 may become an empty Optional. */
    @Test
    void restClientExchangeDoesNotMistakeAnOutageForAMissingBook() throws IOException {
        HttpServer proxy = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        proxy.createContext("/", exchange -> { // a proxy in front of a dead server: 503 without a body
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        proxy.start();
        try {
            BookRestClient client = new BookRestClient("http://localhost:" + proxy.getAddress().getPort());
            assertThatThrownBy(() -> client.find(1)).isInstanceOfSatisfying(CatalogProblemException.class,
                    ex -> assertThat(ex.problem().getStatus()).isEqualTo(503));
            assertThatThrownBy(() -> client.create(new BookRequest("Copy", "Someone", "9780134685991", 2018)))
                    .isInstanceOfSatisfying(CatalogProblemException.class,
                            ex -> assertThat(ex.problem().getStatus()).isEqualTo(503));
        } finally {
            proxy.stop(0);
        }
    }

    @Test
    void restClientListUsesAParameterizedTypeReference() {
        assertThat(new BookRestClient(server.url("")).list("bloch")).extracting(Book::title).containsExactly("Effective Java");
    }
}
