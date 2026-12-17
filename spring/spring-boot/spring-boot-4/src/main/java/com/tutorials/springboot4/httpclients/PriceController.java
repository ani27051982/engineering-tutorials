package com.tutorials.springboot4.httpclients;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;

/**
 * {@code GET /api/books/{id}/price}: the catalogue calling the pricing service.
 *
 * @author Animesh Kumar Dubey
 */
@RestController
public class PriceController {

    private final PricingService pricing;

    /**
     * @param pricing the (proxied, retrying) pricing service
     */
    public PriceController(PricingService pricing) {
        this.pricing = pricing;
    }

    /**
     * @param id catalogue id
     * @return the priced book
     */
    @GetMapping("/api/books/{id}/price")
    public PricedBook price(@PathVariable long id) {
        return pricing.price(id);
    }

    /**
     * The pricing service does not know the ISBN. Controller-local {@code @ExceptionHandler}s only
     * apply to this controller's methods, which keeps remote-call errors next to the remote call.
     *
     * @param ex the 404 thrown by the generated client
     * @return 404 problem
     */
    @ExceptionHandler
    public ProblemDetail noPrice(HttpClientErrorException.NotFound ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND,
                "The pricing service has no price for this book");
        problem.setTitle("Price not available");
        return problem;
    }

    /**
     * The pricing service kept failing after every retry.
     *
     * @param ex the last 5xx
     * @return 502 Bad Gateway problem
     */
    @ExceptionHandler
    public ProblemDetail pricingDown(HttpServerErrorException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY,
                "The pricing service answered " + ex.getStatusCode().value());
        problem.setTitle("Pricing service unavailable");
        return problem;
    }
}
