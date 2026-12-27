package integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import com.tutorials.springmvc7.catalog.Genre;
import com.tutorials.springmvc7.httpservice.CatalogClient;
import com.tutorials.springmvc7.httpservice.CatalogDigest;
import com.tutorials.springmvc7.httpservice.HttpServicesConfig;
import com.tutorials.springmvc7.httpservice.OpsClient;
import com.tutorials.springmvc7.httpservice.SearchClient;
import com.tutorials.springmvc7.query.BookQuery;
import com.tutorials.springmvc7.query.SearchResult;
import com.tutorials.springmvc7.versioning.BookV1;
import com.tutorials.springmvc7.versioning.BookV2;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.service.registry.HttpServiceProxyRegistry;

import support.CatalogServer;

/**
 * A client application (its own Spring context with {@link HttpServicesConfig}) calling the real
 * server through the generated HTTP service clients.
 *
 * <p>Checks that {@code @ImportHttpServices} registered every interface as a bean, that each group
 * got its configuration (base URL for all, version header for "catalog" only), and that the
 * {@code version} attribute of {@code @GetExchange} selects the server's representation.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpServiceGroupsIntegrationTest {

    private static CatalogServer server;
    private static AnnotationConfigApplicationContext clientApp;

    @BeforeAll
    static void start() {
        server = CatalogServer.start();
        // The client application: base URL supplied as a property, like Boot would from application.yml.
        clientApp = new AnnotationConfigApplicationContext();
        clientApp.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test",
                Map.of(HttpServicesConfig.BASE_URL_PROPERTY, server.url(""))));
        clientApp.register(HttpServicesConfig.class);
        clientApp.refresh();
    }

    @AfterAll
    static void stop() {
        clientApp.close();
        server.close();
    }

    /** Every interface became a bean; the registry knows the groups. */
    @Test
    void interfacesAreBeansGroupedByName() {
        HttpServiceProxyRegistry registry = clientApp.getBean(HttpServiceProxyRegistry.class);
        assertThat(registry.getGroupNames()).containsExactlyInAnyOrder("catalog", "ops");
        assertThat(registry.getClient("catalog", CatalogClient.class))
                .isSameAs(clientApp.getBean(CatalogClient.class));
        assertThat(clientApp.getBean(OpsClient.class)).isNotNull();
    }

    /** version = "2.0" on the exchange: the server answers with the 2.0 shape. */
    @Test
    void exchangeVersionSelectsServerRepresentation() {
        BookV2 book = clientApp.getBean(CatalogClient.class).get(3);
        assertThat(book.authors()).hasSize(4);
        assertThat(book.genre()).isEqualTo(Genre.SOFTWARE);
    }

    /** The deprecated version still works and the client can read the sunset header. */
    @Test
    void legacyVersionExposesDeprecationHeaders() {
        ResponseEntity<BookV1> response = clientApp.getBean(CatalogClient.class).getLegacy(1);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().author()).isEqualTo("Joshua Bloch");
        assertThat(response.getHeaders().getFirst("Sunset")).isEqualTo("Wed, 30 Jun 2027 00:00:00 GMT");
    }

    /** The QUERY method through a declarative client. */
    @Test
    void searchClientSendsQueryRequests() {
        SearchResult result = clientApp.getBean(SearchClient.class)
                .search(new BookQuery(null, null, null, Genre.FICTION, null));
        assertThat(result.count()).isEqualTo(2);
    }

    /** A server that accepts the connection and then says nothing must not hold the caller for ever. */
    @Test
    void everyGroupGivesUpOnAServerThatNeverAnswers() throws Exception {
        try (ServerSocket silent = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
             AnnotationConfigApplicationContext app = new AnnotationConfigApplicationContext()) {
            app.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test",
                    Map.of(HttpServicesConfig.BASE_URL_PROPERTY, "http://localhost:" + silent.getLocalPort())));
            app.register(HttpServicesConfig.class);
            app.refresh();
            List<CompletableFuture<?>> calls = List.of(
                    CompletableFuture.supplyAsync(() -> app.getBean(CatalogClient.class).list()),
                    CompletableFuture.supplyAsync(() -> app.getBean(OpsClient.class).stats()));
            for (CompletableFuture<?> call : calls) {
                assertThatThrownBy(() -> call.get(30, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                        .hasCauseInstanceOf(ResourceAccessException.class);
            }
        }
    }

    /** A plain bean built on two clients from two groups. */
    @Test
    void digestCombinesTwoGroups() {
        assertThat(clientApp.getBean(CatalogDigest.class).summary())
                .matches("\\d+ books \\(\\d+ software\\); newest: .+ \\(\\d{4}\\)");
    }
}
