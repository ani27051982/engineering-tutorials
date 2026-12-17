package com.tutorials.springboot3.httpclient;

import java.math.BigDecimal;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * Stand-in for the external pricing service, only in the "demo" profile, so {@code make run} works
 * without any other server: the app calls itself at {@code http://localhost:8080/fake-pricing}.
 * Tests use a separate in-process HTTP server instead (see {@code support.FakePricingServer}).
 *
 * <p>Prices are derived from the ISBN so they are deterministic; ISBNs ending in 0 have no price (404).
 *
 * @author Animesh Kumar Dubey
 */
@RestController
@Profile("demo")
public class FakePricingController {

    /**
     * @param isbn normalised ISBN
     * @return a quote, or 404 for ISBNs ending in 0
     */
    @GetMapping("/fake-pricing/prices/{isbn}")
    public ResponseEntity<PriceQuote> price(@PathVariable String isbn) {
        if (isbn.endsWith("0")) {
            return ResponseEntity.notFound().build();
        }
        // 10.00 plus the last two digits as cents: 9780134685991 -> 10.91 EUR
        BigDecimal amount = BigDecimal.TEN.add(new BigDecimal(isbn.substring(isbn.length() - 2)).movePointLeft(2));
        return ResponseEntity.ok(new PriceQuote(isbn, amount, "EUR"));
    }
}
