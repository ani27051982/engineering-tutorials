package com.tutorials.springboot3.httpclient;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

/**
 * Declarative HTTP client ("HTTP interface", Framework 6.0) for the pricing service.
 *
 * <p>We only declare the interface; {@code HttpServiceProxyFactory} generates an implementation that
 * performs the HTTP call through a {@code RestClient} (see {@link HttpClientConfiguration}). The
 * annotations mirror the server side: {@code @GetExchange} is the client twin of {@code @GetMapping}.
 * It plays the role Feign plays in Spring Cloud, without the extra dependency.
 *
 * @author Animesh Kumar Dubey
 */
@HttpExchange(url = "/prices", accept = "application/json")
public interface PriceClient {

    /**
     * {@code GET {base-url}/prices/{isbn}}.
     *
     * @param isbn normalised ISBN
     * @return the quote; a 404 from the server surfaces as {@code HttpClientErrorException.NotFound}
     */
    @GetExchange("/{isbn}")
    PriceQuote quote(@PathVariable String isbn);
}
