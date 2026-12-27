package unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;

import com.tutorials.springboot4.actuator.CatalogHealthIndicator;
import com.tutorials.springboot4.catalog.Book;
import com.tutorials.springboot4.catalog.BookService;
import com.tutorials.springboot4.catalog.Genre;
import com.tutorials.springboot4.httpclients.PriceClient;
import com.tutorials.springboot4.httpclients.PriceQuote;
import com.tutorials.springboot4.httpclients.PricedBook;
import com.tutorials.springboot4.httpclients.PricingService;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;
import org.springframework.web.client.RestClientException;

/**
 * Unit tests of {@link PricingService} (with a mocked {@link PriceClient}: an interface, so a mock
 * is trivial) and of {@link CatalogHealthIndicator} (Boot 4's {@code spring-boot-health} API).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PricingAndHealthTest {

    /** The service combines the book and the remote quote. */
    @Test
    void pricingCombinesBookAndQuote() {
        BookService books = mock(BookService.class);
        PriceClient prices = mock(PriceClient.class);
        when(books.get(1)).thenReturn(new Book("9780134685991", "Effective Java", null, "Joshua Bloch", 2018, Genre.SOFTWARE));
        when(prices.price("9780134685991")).thenReturn(new PriceQuote("9780134685991", new BigDecimal("10.91"), "EUR"));

        PricedBook priced = new PricingService(books, prices).price(1);

        assertThat(priced).isEqualTo(new PricedBook(1, "Effective Java", new BigDecimal("10.91"), "EUR"));
    }

    /** A quote without an amount or a currency is not passed on as a price of null. */
    @Test
    void incompleteQuoteIsRejected() {
        BookService books = mock(BookService.class);
        PriceClient prices = mock(PriceClient.class);
        when(books.get(1)).thenReturn(new Book("9780134685991", "Effective Java", null, "Joshua Bloch", 2018, Genre.SOFTWARE));
        when(prices.price("9780134685991")).thenReturn(null, new PriceQuote("9780134685991", null, "EUR"),
                new PriceQuote("9780134685991", new BigDecimal("10.91"), null));
        PricingService service = new PricingService(books, prices);

        for (int answer = 0; answer < 3; answer++) {
            assertThatThrownBy(() -> service.price(1)).isInstanceOf(RestClientException.class);
        }
    }

    /** UP with a "books" detail when the catalogue has books. */
    @Test
    void healthIsUpWithBookCount() {
        BookService books = mock(BookService.class);
        when(books.count()).thenReturn(5L);
        Health health = new CatalogHealthIndicator(books).health();
        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("books", 5L);
    }

    /** OUT_OF_SERVICE for an empty catalogue. */
    @Test
    void healthIsOutOfServiceWhenEmpty() {
        BookService books = mock(BookService.class);
        assertThat(new CatalogHealthIndicator(books).health().getStatus()).isEqualTo(Status.OUT_OF_SERVICE);
    }

    /** A failing check is reported DOWN, not thrown. */
    @Test
    void failingCheckIsDown() {
        BookService books = mock(BookService.class);
        when(books.count()).thenThrow(new IllegalStateException("database gone"));
        assertThat(new CatalogHealthIndicator(books).health().getStatus()).isEqualTo(Status.DOWN);
    }
}
