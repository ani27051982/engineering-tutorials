package unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.tutorials.springboot3.catalog.BookController;
import com.tutorials.springboot3.catalog.BookNotFoundException;
import com.tutorials.springboot3.catalog.BookResponse;
import com.tutorials.springboot3.catalog.BookService;
import com.tutorials.springboot3.httpclient.PriceQuote;
import com.tutorials.springboot3.httpclient.PricingService;
import com.tutorials.springboot3.problem.CatalogProblemHandler;
import java.math.BigDecimal;
import java.net.ConnectException;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.web.client.ResourceAccessException;

/**
 * Standalone controller tests written with {@link MockMvcTester} (Framework 6.2), the AssertJ-based
 * alternative to the static {@code perform(...).andExpect(...)} style: requests are built fluently and
 * results are asserted with {@code assertThat}, including JSON paths and type conversion.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BookControllerStandaloneTest {

    private final BookService books = mock(BookService.class);
    private final PricingService pricing = mock(PricingService.class);
    private MockMvcTester mvc;

    @BeforeEach
    void setUp() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mvc = MockMvcTester.create(MockMvcBuilders.standaloneSetup(new BookController(books, pricing))
                .setControllerAdvice(new CatalogProblemHandler())
                .setValidator(validator)
                .build());
    }

    @Test
    void notFoundIsAProblemDocument() {
        when(books.get(9L)).thenThrow(new BookNotFoundException(9L));

        assertThat(mvc.get().uri("/api/books/9"))
                .hasStatus(HttpStatus.NOT_FOUND)
                .hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
                .bodyJson().extractingPath("$.title").isEqualTo("Book not found");
    }

    @Test
    void validationProblemListsSortedErrors() {
        assertThat(mvc.post().uri("/api/books").contentType(MediaType.APPLICATION_JSON)
                .content("{\"isbn\":\"\",\"title\":\"t\",\"author\":\"\",\"publishedYear\":2000,\"copies\":0}"))
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson().extractingPath("$.errors[0]").isEqualTo("author: must not be blank");
    }

    @Test
    void priceCombinesBookAndQuote() {
        when(books.get(1L)).thenReturn(new BookResponse(1L, "9780134757599", "Refactoring", "Martin Fowler", 2018, 2));
        when(pricing.quote("9780134757599"))
                .thenReturn(Optional.of(new PriceQuote("9780134757599", new BigDecimal("10.99"), "EUR")));

        assertThat(mvc.get().uri("/api/books/1/price"))
                .hasStatusOk()
                .bodyJson().extractingPath("$.price.amount").isEqualTo(10.99);
    }

    @Test
    void unreachablePricingServiceIsA502ThatKeepsInternalsToItself() {
        when(books.get(1L)).thenReturn(new BookResponse(1L, "9780134757599", "Refactoring", "Martin Fowler", 2018, 2));
        when(pricing.quote("9780134757599")).thenThrow(new ResourceAccessException(
                "I/O error on GET request for \"http://pricing.internal:9000/prices/9780134757599\"", new ConnectException()));

        assertThat(mvc.get().uri("/api/books/1/price"))
                .hasStatus(HttpStatus.BAD_GATEWAY)
                .hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
                .bodyText().contains("Pricing service unavailable").doesNotContain("pricing.internal");
    }

    @Test
    void createAnswers201WithLocation() {
        when(books.create(any())).thenReturn(new BookResponse(5L, "9780134757599", "Refactoring", "Martin Fowler", 2018, 2));

        assertThat(mvc.post().uri("/api/books").contentType(MediaType.APPLICATION_JSON)
                .content("{\"isbn\":\"978-0-13-475759-9\",\"title\":\"Refactoring\",\"author\":\"Martin Fowler\",\"publishedYear\":2018,\"copies\":2}"))
                .hasStatus(HttpStatus.CREATED)
                .hasHeader("Location", "http://localhost/api/books/5");
    }

    @Test
    void locationLeavesOutTheQueryOfTheRequest() {
        when(books.create(any())).thenReturn(new BookResponse(5L, "9780134757599", "Refactoring", "Martin Fowler", 2018, 2));

        assertThat(mvc.post().uri("/api/books?source=import").contentType(MediaType.APPLICATION_JSON)
                .content("{\"isbn\":\"978-0-13-475759-9\",\"title\":\"Refactoring\",\"author\":\"Martin Fowler\",\"publishedYear\":2018,\"copies\":2}"))
                .hasStatus(HttpStatus.CREATED)
                .hasHeader("Location", "http://localhost/api/books/5");
    }
}
