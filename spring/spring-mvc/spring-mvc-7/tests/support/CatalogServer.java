package support;

import com.tutorials.springmvc7.bootstrap.BookCatalogInitializer;
import com.tutorials.springmvc7.jackson3.CatalogJson;
import com.tutorials.springmvc7.resilience.WarehouseClient;

import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.client.RestTestClient;

/**
 * The whole application on a real embedded Tomcat, plus a {@link RestTestClient} bound to it.
 *
 * <p>{@code RestTestClient} (Spring 7.0) is the non-reactive sibling of {@code WebTestClient}: the
 * same fluent "exchange then expect" style, built on {@code RestClient}, without needing
 * WebFlux on the classpath. {@code bindToServer()} sends real HTTP requests.
 *
 * <p>"Today" is frozen at {@link #TODAY} through the {@code catalog.today} system property, so
 * books created in tests always carry the same date and golden files stay stable.
 *
 * @author Animesh Kumar Dubey
 */
public final class CatalogServer implements AutoCloseable {

    /** The frozen date for books added during tests. */
    public static final String TODAY = "2026-06-15";

    private final EmbeddedTomcat tomcat;
    private final RestTestClient client;

    private CatalogServer(EmbeddedTomcat tomcat) {
        this.tomcat = tomcat;
        this.client = RestTestClient.bindToServer()
                .baseUrl(tomcat.url(""))
                // Decode bodies with the application's own Jackson 3 mapper (lower-case genres).
                .configureMessageConverters(c -> c.withJsonConverter(new JacksonJsonHttpMessageConverter(CatalogJson.builder())))
                .build();
    }

    /**
     * Starts a fresh server: fresh contexts, fresh seeded catalogue.
     *
     * @return the running server; close it in {@code @AfterAll}
     */
    public static CatalogServer start() {
        // Read by CatalogConfig's clock bean: system properties win over catalog.properties.
        System.setProperty("catalog.today", TODAY);
        return new CatalogServer(EmbeddedTomcat.start(BookCatalogInitializer.class));
    }

    /** @return a client sending real HTTP requests to this server */
    public RestTestClient client() {
        return client;
    }

    /**
     * @param path absolute path
     * @return full URL on this server
     */
    public String url(String path) {
        return tomcat.url(path);
    }

    /** @return the simulated warehouse of this server, to program failures */
    public WarehouseClient warehouse() {
        return tomcat.rootContext().getBean(WarehouseClient.class);
    }

    @Override
    public void close() {
        tomcat.close();
        System.clearProperty("catalog.today");
    }
}
