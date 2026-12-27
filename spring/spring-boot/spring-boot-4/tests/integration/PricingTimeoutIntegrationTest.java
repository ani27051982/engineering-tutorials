package integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.tutorials.springboot4.SpringBoot4TutorialApplication;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;

import support.FakePricingServer;
import support.PricingServerExtension;

/**
 * A pricing service that accepts the connection and then goes quiet. The read timeout of the
 * "pricing" group (1 second here, 2 in application.yml) ends each attempt, {@code @Retryable} tries
 * again, and the caller gets the same 502 problem as for a service that keeps answering 503.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@SpringBootTest(classes = SpringBoot4TutorialApplication.class, webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = "spring.http.serviceclient.pricing.read-timeout=1s")
@AutoConfigureRestTestClient
class PricingTimeoutIntegrationTest {

    @Autowired
    private RestTestClient client;

    /** The shared fake server; reset around every test. */
    private final FakePricingServer server = PricingServerExtension.server();

    /** Points the pricing group at the fake server. */
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PricingServerExtension.register(registry);
    }

    @BeforeEach
    @AfterEach
    void reset() {
        server.reset();
    }

    /** One request times out, the retry is answered: the caller only sees a slower 200. */
    @Test
    void oneTimeoutIsRetried() {
        server.stallNextRequests(1);
        client.get().uri("/api/books/1/price").exchange().expectStatus().isOk();
        assertThat(server.requestCount()).isEqualTo(2);
    }

    /** No answer to any attempt: 502 problem after exactly three timeouts, not a plain 500. */
    @Test
    void persistentTimeoutBecomes502AfterThreeAttempts() {
        server.stallNextRequests(10);
        client.get().uri("/api/books/1/price").exchange()
                .expectStatus().isEqualTo(502)
                .expectBody()
                .jsonPath("$.title").isEqualTo("Pricing service unavailable")
                .jsonPath("$.detail").isEqualTo("The pricing service gave no usable answer");
        assertThat(server.requestCount()).isEqualTo(3);
    }

    /** The status line came in time but the body never ends: also retried, also a 502. */
    @Test
    void stalledBodyBecomes502AfterThreeAttempts() {
        server.stallBodyOfNextRequests(10);
        client.get().uri("/api/books/1/price").exchange()
                .expectStatus().isEqualTo(502)
                .expectBody()
                .jsonPath("$.title").isEqualTo("Pricing service unavailable")
                .jsonPath("$.detail").isEqualTo("The pricing service gave no usable answer");
        assertThat(server.requestCount()).isEqualTo(3);
    }
}
