package support;

import org.springframework.test.context.DynamicPropertyRegistry;

/**
 * One {@link FakePricingServer} shared by every Spring Boot test in the JVM.
 *
 * <p>Why shared: Spring caches application contexts between test classes. If each class started
 * its own fake server on a new port, the cached context would still point at the first (closed)
 * one. A single server, started lazily and never stopped before the JVM exits, keeps the cache
 * valid and the tests fast.
 *
 * @author Animesh Kumar Dubey
 */
public final class PricingServerExtension {

    /** Started on first use; the JVM's exit stops it. */
    private static FakePricingServer server;

    private PricingServerExtension() {
    }

    /** @return the shared fake pricing server */
    public static synchronized FakePricingServer server() {
        if (server == null) {
            server = FakePricingServer.start();
            Runtime.getRuntime().addShutdownHook(new Thread(server::close));
        }
        return server;
    }

    /**
     * Points the "pricing" HTTP service group at the fake server. Call from a
     * {@code @DynamicPropertySource} method.
     *
     * @param registry the test's dynamic properties
     */
    public static void register(DynamicPropertyRegistry registry) {
        registry.add("spring.http.serviceclient.pricing.base-url", () -> server().baseUrl());
    }
}
