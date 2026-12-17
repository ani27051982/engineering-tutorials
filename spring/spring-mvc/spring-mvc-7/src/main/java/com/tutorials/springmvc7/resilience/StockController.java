package com.tutorials.springmvc7.resilience;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP face of {@link StockService}. Errors (retries exhausted, reindex already running) are
 * turned into problem details by the {@code problem} package.
 *
 * @author Animesh Kumar Dubey
 */
@RestController
public class StockController {

    private final StockService stock;

    /**
     * @param stock the (proxied) stock service
     */
    public StockController(StockService stock) {
        this.stock = stock;
    }

    /**
     * @param id catalogue id
     * @return copies in stock
     */
    @GetMapping("/api/books/{id}/stock")
    public StockLevel stock(@PathVariable long id) {
        return stock.stockFor(id);
    }

    /**
     * Starts a reindex; a second concurrent call gets 503.
     *
     * @return {"message": "..."}
     */
    @PostMapping("/api/ops/reindex")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String, String> reindex() {
        return Map.of("message", stock.reindex());
    }
}
