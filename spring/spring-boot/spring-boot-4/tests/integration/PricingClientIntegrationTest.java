package integration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.BeforeEach;
import com.tutorials.springboot4.SpringBoot4TutorialApplication;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;

import com.tutorials.springboot4.httpclients.PriceClient;

import support.FakePricingServer;
import support.PricingServerExtension;

/**
 * The "pricing" HTTP service group against a fake server: Boot 4 builds the client from
 * {@code spring.http.serviceclient.pricing.*}, inserts the API version header, and
 * {@code @Retryable} on {@code PricingService} retries 5xx answers.
 *
 * <p>The tests live outside the application package, so {@code classes} names the
 * {@code @SpringBootApplication} explicitly instead of relying on the upward package search.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@SpringBootTest(classes = SpringBoot4TutorialApplication.class, webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
class PricingClientIntegrationTest {

    @Autowired
    private RestTestClient client;

    @Autowired
    private PriceClient priceClient;

    /** The shared fake server; reset before every test. */
    private final FakePricingServer server = PricingServerExtension.server();

    /** Points the pricing group at the fake server. */
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PricingServerExtension.register(registry);
    }

    @BeforeEach
    void reset() {
        server.reset();
    }

    /** The proxy is a bean, and the fake answers 400 unless API-Version: 2.0 was inserted. */
    @Test
    void generatedClientSendsTheConfiguredVersionHeader() {
        var quote = priceClient.price("9780134685991");
        assertThat(quote.amount()).hasToString("10.91");
        assertThat(quote.currency()).isEqualTo("EUR");
    }

    /** Through the app: book plus remote price. */
    @Test
    void priceEndpointCombinesBookAndQuote() {
        client.get().uri("/api/books/2/price").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.title").isEqualTo("Clean Code")
                .jsonPath("$.amount").isEqualTo(10.84);
        assertThat(server.requestCount()).isEqualTo(1);
    }

    /** Two 503s, then success: three requests in total, the caller never sees the failures. */
    @Test
    void transientFailuresAreRetried() {
        server.failNextRequests(2);
        client.get().uri("/api/books/1/price").exchange().expectStatus().isOk();
        assertThat(server.requestCount()).isEqualTo(3);
    }

    /** Still failing after maxRetries = 2: 502 problem after exactly three attempts. */
    @Test
    void persistentFailureBecomes502AfterThreeAttempts() {
        server.failNextRequests(10);
        client.get().uri("/api/books/1/price").exchange()
                .expectStatus().isEqualTo(502)
                .expectBody().jsonPath("$.title").isEqualTo("Pricing service unavailable");
        assertThat(server.requestCount()).isEqualTo(3);
    }

    /** A 200 without a price is no usable answer either: a 502, not a NullPointerException in our service. */
    @Test
    void emptyAnswerBecomes502() {
        server.emptyNextRequests(1);
        client.get().uri("/api/books/1/price").exchange()
                .expectStatus().isEqualTo(502)
                .expectBody().jsonPath("$.detail").isEqualTo("The pricing service gave no usable answer");
        assertThat(server.requestCount()).isEqualTo(1);
    }

    /** A 4xx is not in the includes list: no retry, one request, mapped to 404. */
    @Test
    void notFoundIsNotRetried() {
        // Design Patterns' ISBN ends in 0: the fake server has no price for it.
        client.get().uri("/api/books/3/price").exchange()
                .expectStatus().isNotFound()
                .expectBody().jsonPath("$.title").isEqualTo("Price not available");
        assertThat(server.requestCount()).isEqualTo(1);
    }
}
