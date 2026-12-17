package com.tutorials.springmvc6.httpinterface;

import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

/**
 * Creates HTTP interface clients backed by a {@link RestClient}.
 *
 * <p>The recipe (Spring 6.1+): a {@code RestClient} does the HTTP work, a
 * {@link RestClientAdapter} plugs it into the HTTP interface machinery, and
 * {@link HttpServiceProxyFactory} creates a JDK proxy implementing the interface. In 6.0 only
 * the reactive {@code WebClient} could back an HTTP interface; RestClient support came in 6.1.
 * (Spring 7 adds a registry that creates and configures such clients as beans, see spring-mvc-7.)
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpInterfaceClients {

    private HttpInterfaceClients() {
    }

    /**
     * @param type    the HTTP interface, e.g. {@code BookClient.class}
     * @param baseUrl scheme, host and port, e.g. {@code http://localhost:8080}
     * @param <T>     interface type
     * @return a ready-to-use client
     */
    public static <T> T create(Class<T> type, String baseUrl) {
        RestClient restClient = RestClient.builder().baseUrl(baseUrl).build();
        HttpServiceProxyFactory factory = HttpServiceProxyFactory
                .builderFor(RestClientAdapter.create(restClient))
                .build();
        return factory.createClient(type);
    }
}
