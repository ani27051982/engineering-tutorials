package integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.tutorials.springboot3.SpringBoot3TutorialApplication;
import com.tutorials.springboot3.catalog.BookResponse;
import com.tutorials.springboot3.catalog.BookService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import support.FakePricingServer;
import support.FakePricingServer.Behaviour;
import support.SampleBooks;

/**
 * What our caller gets when the pricing service is broken: a 502 problem document, whichever way it
 * broke, a 200 without a price included. Only a status code tells {@code HttpServerErrorException} from the rest; a timeout and a
 * refused connection have none, so each case runs over a real socket.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@SpringBootTest(classes = SpringBoot3TutorialApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "catalog.pricing.timeout=500ms")
class PricingFailureIntegrationTest {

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

    @ParameterizedTest
    @EnumSource(mode = EnumSource.Mode.EXCLUDE, names = "HEALTHY")
    void aBrokenPricingServiceIsA502Problem(Behaviour behaviour) {
        BookResponse book = books.create(SampleBooks.book(
                SampleBooks.isbn13("97940000001" + behaviour.ordinal()), "Priced later", "P"));
        PRICING.behave(behaviour);

        assertBadGateway(http.getForEntity("/api/books/" + book.id() + "/price", JsonNode.class));

        // The book itself does not depend on the pricing service.
        assertThat(http.getForEntity("/api/books/" + book.id(), JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private static void assertBadGateway(ResponseEntity<JsonNode> answer) {
        assertThat(answer.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(answer.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(answer.getBody().get("title").asText()).isEqualTo("Pricing service unavailable");
        assertThat(answer.getBody().get("detail").asText()).isEqualTo("The pricing service gave no usable answer");
    }
}
