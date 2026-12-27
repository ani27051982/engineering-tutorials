package com.tutorials.springboot4.httpclients;

import java.io.IOException;

import com.tutorials.springboot4.catalog.Book;
import com.tutorials.springboot4.catalog.BookService;

import org.jspecify.annotations.Nullable;
import org.springframework.resilience.annotation.Retryable;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClientException;

/**
 * Prices a catalogue book through the declarative {@link PriceClient}.
 *
 * <p>{@code @Retryable} (Spring Framework 7, activated by {@code @EnableResilientMethods} on the
 * application class) retries the remote call on 5xx answers and I/O errors, the typical transient
 * failures. {@code includes} is matched against the exception and its causes, so
 * {@code IOException} covers a refused connection and a timeout ({@code ResourceAccessException})
 * as well as an answer that breaks off half-way (a plain {@code RestClientException}). A 404 from
 * the pricing service ({@code HttpClientErrorException}) is not retried.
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
    @Retryable(includes = {HttpServerErrorException.class, IOException.class},
            maxRetries = 2, delay = 50, multiplier = 2.0)
    public PricedBook price(long bookId) {
        Book book = books.get(bookId);
        @Nullable PriceQuote quote = prices.price(book.getIsbn());
        if (quote == null || quote.amount() == null || quote.currency() == null) {
            // A 200 with an empty body or without a price: a broken answer, which PriceController maps to a 502.
            throw new RestClientException("The pricing service answered " + book.getIsbn() + " without a price");
        }
        return new PricedBook(bookId, book.getTitle(), quote.amount(), quote.currency());
    }
}
