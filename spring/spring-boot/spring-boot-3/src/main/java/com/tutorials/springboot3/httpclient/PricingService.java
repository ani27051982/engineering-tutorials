package com.tutorials.springboot3.httpclient;

import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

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
     * So does a 200 without a price, for which the generated client returns {@code null}.
     *
     * @param isbn normalised ISBN
     * @return the quote, or empty when the service has no price
     */
    public Optional<PriceQuote> quote(String isbn) {
        try {
            return Optional.of(requirePrice(priceClient.quote(isbn), isbn));
        } catch (HttpClientErrorException.NotFound notPriced) {
            return Optional.empty();
        }
    }

    /**
     * Fluent style: the same call written out with {@link RestClient}. {@code exchange} hands us the
     * response before any status handling or body conversion, so a 404 is plain code here instead of a
     * caught exception. {@code retrieve()} with an {@code onStatus} handler that ignores the 404 would
     * not do: it goes on to convert the 404's body, and an error document becomes a quote full of nulls.
     *
     * @param isbn normalised ISBN
     * @return the quote, or empty when the service has no price
     */
    public Optional<PriceQuote> quoteFluent(String isbn) {
        return restClient.get()
                .uri("/prices/{isbn}", isbn)           // URI template variables are encoded for us
                .exchange((request, response) -> {     // closes the response when this function returns
                    HttpStatusCode status = response.getStatusCode();
                    if (status.isSameCodeAs(HttpStatus.NOT_FOUND)) {
                        return Optional.empty();
                    }
                    if (status.isError()) {            // with exchange, 4xx and 5xx no longer throw by themselves
                        throw new RestClientResponseException("pricing service rejected " + isbn + ": " + status,
                                status, response.getStatusText(), response.getHeaders(), null, null);
                    }
                    return Optional.of(requirePrice(response.bodyTo(PriceQuote.class), isbn));
                });
    }

    /** A 200 with an empty body, {@code {}} or {@code null} is a broken answer, not "no price" and not our bug. */
    private static PriceQuote requirePrice(PriceQuote quote, String isbn) {
        if (quote == null || quote.amount() == null || quote.currency() == null) {
            throw new RestClientException("The pricing service answered " + isbn + " without a price");
        }
        return quote;
    }
}
