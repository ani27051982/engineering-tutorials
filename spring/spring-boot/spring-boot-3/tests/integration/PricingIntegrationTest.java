package integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.tutorials.springboot3.SpringBoot3TutorialApplication;
import com.tutorials.springboot3.catalog.BookResponse;
import com.tutorials.springboot3.catalog.BookService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import support.FakePricingServer;
import support.SampleBooks;

/**
 * The HTTP interface client calling a real (fake) pricing server over a socket.
 *
 * <p>{@code @DynamicPropertySource} adds properties whose values are only known at runtime (here the
 * fake server's random port) before the context starts. It is the same mechanism Testcontainers uses.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@SpringBootTest(classes = SpringBoot3TutorialApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PricingIntegrationTest {

    private static final FakePricingServer PRICING = FakePricingServer.start();

    @DynamicPropertySource
    static void pricingUrl(DynamicPropertyRegistry registry) {
        registry.add("catalog.pricing.base-url", PRICING::baseUrl);
    }

    @AfterAll
    static void stopPricing() {
        PRICING.close();
    }

    @Autowired
    private TestRestTemplate http;

    @Autowired
    private BookService books;

    @Test
    void pricedBookIncludesTheQuote() {
        // 979400000001 gets check digit 6, so the fake server prices it at 10.16 EUR.
        BookResponse book = books.create(SampleBooks.book(SampleBooks.isbn13("979400000001"), "Priced", "P"));
        assertThat(book.isbn()).doesNotEndWith("0");

        JsonNode priced = http.getForObject("/api/books/" + book.id() + "/price", JsonNode.class);

        assertThat(priced.at("/price/currency").asText()).isEqualTo("EUR");
        assertThat(priced.at("/price/amount").decimalValue()).isGreaterThan(java.math.BigDecimal.TEN);
        assertThat(PRICING.requestCount()).isPositive();
    }

    @Test
    void unpricedBookHasANullPrice() {
        // 979400000003 gets check digit 0, so the fake server answers 404 ("not priced").
        String isbn = SampleBooks.isbn13("979400000003");
        assertThat(isbn).endsWith("0");
        BookResponse book = books.create(SampleBooks.book(isbn, "Unpriced", "U"));

        JsonNode priced = http.getForObject("/api/books/" + book.id() + "/price", JsonNode.class);

        assertThat(priced.get("price").isNull()).isTrue();
        assertThat(priced.at("/book/title").asText()).isEqualTo("Unpriced");
    }
}
