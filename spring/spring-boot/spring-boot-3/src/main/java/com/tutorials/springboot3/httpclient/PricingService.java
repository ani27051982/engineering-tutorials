package com.tutorials.springboot3.httpclient;

import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

/**
 * Gets prices from the pricing service, showing both client styles side by side:
 * the declarative {@link PriceClient} and the fluent {@link RestClient} API.
 *
 * <p>Registered as a bean by {@link PricingConfiguration}, so it stays a plain class that unit tests
 * construct directly.
 *
 * @author Animesh Kumar Dubey
 */
public class PricingService {

    private final PriceClient priceClient;
    private final RestClient restClient;

    /**
     * @param priceClient declarative client
     * @param restClient  the same service through the fluent API
     */
    public PricingService(PriceClient priceClient, RestClient restClient) {
        this.priceClient = priceClient;
        this.restClient = restClient;
    }

    /**
     * Declarative style: one interface method call. A 404 means "not priced", which is a normal
     * answer for us, so it becomes {@link Optional#empty()}. Every other failure (5xx, a timeout...)
     * propagates as a {@code RestClientException}, which {@code CatalogProblemHandler} answers with a 502.
     *
     * @param isbn normalised ISBN
     * @return the quote, or empty when the service has no price
     */
    public Optional<PriceQuote> quote(String isbn) {
        try {
            return Optional.of(priceClient.quote(isbn));
        } catch (HttpClientErrorException.NotFound notPriced) {
            return Optional.empty();
        }
    }

    /**
     * Fluent style: the same call written out with {@link RestClient}. {@code onStatus} turns a 404
     * into "no body" instead of an exception, so no try/catch is needed.
     *
     * @param isbn normalised ISBN
     * @return the quote, or empty when the service has no price
     */
    public Optional<PriceQuote> quoteFluent(String isbn) {
        PriceQuote quote = restClient.get()
                .uri("/prices/{isbn}", isbn)           // URI template variables are encoded for us
                .retrieve()
                .onStatus(HttpStatusCode::is4xxClientError, (request, response) -> {
                    if (response.getStatusCode() != HttpStatus.NOT_FOUND) {
                        throw new IllegalStateException("pricing service rejected " + isbn + ": " + response.getStatusCode());
                    }
                    // For a 404 we do nothing: the handler "handles" it and body() returns null below.
                })
                .body(PriceQuote.class);
        return Optional.ofNullable(quote);
    }
}
