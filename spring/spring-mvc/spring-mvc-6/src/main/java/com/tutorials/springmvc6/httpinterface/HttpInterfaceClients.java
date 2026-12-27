package com.tutorials.springmvc6.httpinterface;

import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

import java.net.http.HttpClient;
import java.time.Duration;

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
     * Limits for every client of this tutorial. A {@code RestClient} has none by default: a server
     * that accepts the connection and never answers would hold the calling thread for ever.
     *
     * @return the JDK HTTP client, 2 seconds to connect and 5 seconds for the answer
     */
    public static ClientHttpRequestFactory requestFactory() {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
        factory.setReadTimeout(Duration.ofSeconds(5));
        return factory;
    }

    /**
     * @param type    the HTTP interface, e.g. {@code BookClient.class}
     * @param baseUrl scheme, host and port, e.g. {@code http://localhost:8080}
     * @param <T>     interface type
     * @return a ready-to-use client
     */
    public static <T> T create(Class<T> type, String baseUrl) {
        RestClient restClient = RestClient.builder().baseUrl(baseUrl).requestFactory(requestFactory()).build();
        HttpServiceProxyFactory factory = HttpServiceProxyFactory
                .builderFor(RestClientAdapter.create(restClient))
                .build();
        return factory.createClient(type);
    }
}
