package unit;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;

import com.tutorials.springboot4.httpclients.PriceController;
import com.tutorials.springboot4.httpclients.PricingService;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.web.client.HttpClientErrorException;

/**
 * Which {@code @ExceptionHandler} of {@link PriceController} answers for a remote error that the
 * fake server cannot produce on demand.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PriceControllerTest {

    /** A 4xx other than 404 means our request was refused: a 502 for the caller, not a 404 or a 500. */
    @Test
    void refusedRequestIsA502() {
        PricingService pricing = mock(PricingService.class);
        when(pricing.price(1)).thenThrow(HttpClientErrorException.create(HttpStatus.BAD_REQUEST, "Bad Request",
                HttpHeaders.EMPTY, new byte[0], StandardCharsets.UTF_8));

        RestTestClient.bindToController(new PriceController(pricing)).build()
                .get().uri("/api/books/1/price").exchange()
                .expectStatus().isEqualTo(502)
                .expectBody()
                .jsonPath("$.title").isEqualTo("Pricing service unavailable")
                .jsonPath("$.detail").isEqualTo("The pricing service gave no usable answer");
    }
}
