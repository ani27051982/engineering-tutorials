package com.tutorials.springboot4.httpclients;

import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

/**
 * Declarative client for the external pricing service. There is no implementation and no
 * {@code @Bean} method: {@code @ImportHttpServices} in {@link HttpClientsConfiguration} makes it a
 * bean, and Boot configures its RestClient from {@code spring.http.serviceclient.pricing.*}
 * (base URL, timeouts, and the API version header it sends).
 *
 * @author Animesh Kumar Dubey
 */
@HttpExchange(url = "/prices", accept = "application/json")
public interface PriceClient {

    /**
     * @param isbn the book's ISBN
     * @return its price, or {@code null} when a successful answer has no body
     */
    @GetExchange("/{isbn}")
    @Nullable PriceQuote price(@PathVariable String isbn);
}
