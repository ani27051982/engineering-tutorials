package com.tutorials.springmvc7.httpservice;

import java.net.http.HttpClient;
import java.time.Duration;

import com.tutorials.springmvc7.jackson3.CatalogJson;
import com.tutorials.springmvc7.versioning.ApiVersions;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.web.client.ApiVersionInserter;
import org.springframework.web.client.support.RestClientHttpServiceGroupConfigurer;
import org.springframework.web.service.registry.ImportHttpServices;

/**
 * Client-side configuration: turns the {@code @HttpExchange} interfaces into beans, grouped.
 *
 * <p>This is configuration for an application that CALLS the catalogue (the integration tests
 * start one against the running server). It is not part of the server's own contexts.
 *
 * <p>How HTTP service groups work (Spring 7.0):
 * <ol>
 *   <li>{@code @ImportHttpServices(group = "...", types = ...)} declares interfaces and the group
 *       they belong to. Each group gets ONE {@code RestClient}, shared by its interfaces, and every
 *       interface becomes an injectable bean (a proxy).</li>
 *   <li>A {@link RestClientHttpServiceGroupConfigurer} bean configures the groups' clients:
 *       {@code forEachClient} for all groups, {@code filterByName(...)} first to target some.</li>
 *   <li>{@code HttpServiceProxyRegistry} (also a bean) gives access to every proxy by group.</li>
 * </ol>
 * Spring Boot 4 does steps 2 and 3 from properties ({@code spring.http.serviceclient.<group>.*});
 * without Boot we write the configurer ourselves.
 *
 * @author Animesh Kumar Dubey
 */
@Configuration(proxyBeanMethods = false)
@ImportHttpServices(group = "catalog", types = {CatalogClient.class, SearchClient.class})
@ImportHttpServices(group = "ops", types = OpsClient.class)
public class HttpServicesConfig {

    /** Property holding the catalogue server's base URL, e.g. {@code http://localhost:8080}. */
    public static final String BASE_URL_PROPERTY = "catalog.base-url";

    /**
     * Configures the RestClient of every group.
     *
     * @param env where the base URL comes from
     * @return the group configurer, picked up by the HTTP service registry
     */
    @Bean
    public RestClientHttpServiceGroupConfigurer catalogGroupsConfigurer(Environment env) {
        String baseUrl = env.getRequiredProperty(BASE_URL_PROPERTY);
        return groups -> {
            // 1) Every group: same server, time limits, and Jackson 3 configured exactly like the
            //    server (lower-case genres, tolerant of unknown fields).
            groups.forEachClient((group, builder) -> builder
                    .baseUrl(baseUrl)
                    .requestFactory(requestFactory())
                    .configureMessageConverters(converters -> converters
                            .withJsonConverter(new JacksonJsonHttpMessageConverter(CatalogJson.builder()))));
            // 2) Only the "catalog" group: write @HttpExchange(version=...) into the API-Version
            //    header. The filter is reset after each forEach... call, so filters never leak
            //    from one call to the next.
            groups.filterByName("catalog").forEachClient((group, builder) -> builder
                    .apiVersionInserter(ApiVersionInserter.useHeader(ApiVersions.HEADER)));
        };
    }

    /**
     * A {@code RestClient} has no time limits by default: a server that accepts the connection and
     * never answers would hold the calling thread for ever.
     *
     * @return the JDK HTTP client, 2 seconds to connect and 5 seconds for the answer
     */
    private static ClientHttpRequestFactory requestFactory() {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
        factory.setReadTimeout(Duration.ofSeconds(5));
        return factory;
    }

    /**
     * An ordinary bean that uses the generated clients: they are injected like any other bean.
     *
     * @param catalog the catalogue client proxy
     * @param ops     the operations client proxy
     * @return the digest service
     */
    @Bean
    public CatalogDigest catalogDigest(CatalogClient catalog, OpsClient ops) {
        return new CatalogDigest(catalog, ops);
    }
}
