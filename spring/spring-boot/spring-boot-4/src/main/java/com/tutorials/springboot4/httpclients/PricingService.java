package com.tutorials.springboot4.httpclients;

import com.tutorials.springboot4.catalog.Book;
import com.tutorials.springboot4.catalog.BookService;

import org.springframework.resilience.annotation.Retryable;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

/**
 * Prices a catalogue book through the declarative {@link PriceClient}.
 *
 * <p>{@code @Retryable} (Spring Framework 7, activated by {@code @EnableResilientMethods} on the
 * application class) retries the remote call on 5xx answers and I/O errors, the typical transient
 * failures. A 404 from the pricing service ({@code HttpClientErrorException}) is not retried.
 *
 * @author Animesh Kumar Dubey
 */
@Service
public class PricingService {

    private final BookService books;
    private final PriceClient prices;

    /**
     * @param books  the catalogue
     * @param prices the generated pricing client
     */
    public PricingService(BookService books, PriceClient prices) {
        this.books = books;
        this.prices = prices;
    }

    /**
     * @param bookId catalogue id
     * @return the book with its price
     */
    @Retryable(includes = {HttpServerErrorException.class, ResourceAccessException.class},
            maxRetries = 2, delay = 50, multiplier = 2.0)
    public PricedBook price(long bookId) {
        Book book = books.get(bookId);
        PriceQuote quote = prices.price(book.getIsbn());
        return new PricedBook(bookId, book.getTitle(), quote.amount(), quote.currency());
    }
}
