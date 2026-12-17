package com.tutorials.springmvc6.observability;

import io.micrometer.observation.ObservationRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.filter.ServerHttpObservationFilter;

/**
 * Wires Spring 6's HTTP server observations (root context).
 *
 * <p>{@link ServerHttpObservationFilter} (6.0) starts an {@code http.server.requests}
 * observation for every request and stops it when the response is complete; Spring MVC adds the
 * matched URI pattern on the way. With Spring Boot this is auto-configured; without Boot it is
 * one registry bean and one filter (registered in {@code bootstrap.BookCatalogInitializer}
 * through a {@code DelegatingFilterProxy}, so the filter itself can be a Spring bean).
 *
 * @author Animesh Kumar Dubey
 */
@Configuration(proxyBeanMethods = false)
public class ObservabilityConfig {

    /** Bean name the DelegatingFilterProxy in the initializer looks up. */
    public static final String FILTER_BEAN = "httpObservationFilter";

    /**
     * @return the handler keeping recent requests in memory
     */
    @Bean
    public RecentRequests recentRequests() {
        return new RecentRequests();
    }

    /**
     * @param recentRequests the handler to register
     * @return the registry all observations go through
     */
    @Bean
    public ObservationRegistry observationRegistry(RecentRequests recentRequests) {
        ObservationRegistry registry = ObservationRegistry.create();
        // Without at least one handler the registry is "noop" and nothing is recorded.
        registry.observationConfig().observationHandler(recentRequests);
        return registry;
    }

    /**
     * @param observationRegistry the registry
     * @return the servlet filter that observes every request
     */
    @Bean(name = FILTER_BEAN)
    public ServerHttpObservationFilter httpObservationFilter(ObservationRegistry observationRegistry) {
        return new ServerHttpObservationFilter(observationRegistry);
    }
}
