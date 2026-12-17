package com.tutorials.springboot4.httpclients;

import java.math.BigDecimal;

import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * A pretend external pricing service served by the app itself, only in the "demo" profile, so
 * {@code make run} works without another process. Tests use {@code tests/support/FakePricingServer}
 * (a separate JDK HTTP server) instead.
 *
 * <p>It answers version 2.0 only: the client must send {@code API-Version: 2.0}, which Boot does
 * from {@code spring.http.serviceclient.pricing.apiversion.*}. Rule: 10.00 plus the ISBN's last two
 * digits as cents, in EUR.
 *
 * @author Animesh Kumar Dubey
 */
@RestController
@Profile("demo")
public class FakePricingController {

    /**
     * @param isbn the ISBN
     * @return its made-up price
     */
    @GetMapping(path = "/fake-pricing/prices/{isbn}", version = "2.0")
    public PriceQuote price(@PathVariable String isbn) {
        return new PriceQuote(isbn, new BigDecimal("10." + isbn.substring(isbn.length() - 2)), "EUR");
    }
}
