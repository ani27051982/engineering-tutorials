package unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withResourceNotFound;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.tutorials.springboot3.httpclient.PriceClient;
import com.tutorials.springboot3.httpclient.PriceQuote;
import com.tutorials.springboot3.httpclient.PricingService;
import java.math.BigDecimal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

/**
 * Unit tests of both client styles against {@link MockRestServiceServer}, which plugs a fake transport
 * into the {@code RestClient.Builder}: no socket is opened, and every expected request is verified.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PricingServiceTest {

    private static final String QUOTE_JSON = "{\"isbn\":\"9780134757599\",\"amount\":10.99,\"currency\":\"EUR\"}";

    private MockRestServiceServer server;
    private PricingService service;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://pricing.test");
        server = MockRestServiceServer.bindTo(builder).build(); // must happen before build()
        RestClient restClient = builder.build();
        PriceClient priceClient = HttpServiceProxyFactory.builderFor(RestClientAdapter.create(restClient)).build()
                .createClient(PriceClient.class);
        service = new PricingService(priceClient, restClient);
    }

    @Test
    void declarativeClientReturnsTheQuote() {
        server.expect(requestTo("http://pricing.test/prices/9780134757599"))
                .andRespond(withSuccess(QUOTE_JSON, MediaType.APPLICATION_JSON));

        assertThat(service.quote("9780134757599"))
                .contains(new PriceQuote("9780134757599", new BigDecimal("10.99"), "EUR"));
        server.verify();
    }

    @Test
    void declarativeClientTurns404IntoEmpty() {
        server.expect(requestTo("http://pricing.test/prices/9780000000000")).andRespond(withResourceNotFound());

        assertThat(service.quote("9780000000000")).isEmpty();
    }

    @Test
    void declarativeClientPropagatesServerErrors() {
        server.expect(requestTo("http://pricing.test/prices/9780134757599")).andRespond(withServerError());

        assertThatThrownBy(() -> service.quote("9780134757599")).isInstanceOf(HttpServerErrorException.class);
    }

    /** 200 with no body, an empty object, JSON null: an answer, but no price. Not "unpriced" and not our bug. */
    @ParameterizedTest
    @ValueSource(strings = {"", "{}", "null"})
    void bothClientsRejectA200WithoutAPrice(String body) {
        server.expect(ExpectedCount.twice(), requestTo("http://pricing.test/prices/9780134757599"))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> service.quote("9780134757599")).isInstanceOf(RestClientException.class);
        assertThatThrownBy(() -> service.quoteFluent("9780134757599")).isInstanceOf(RestClientException.class);
    }

    @Test
    void fluentClientReturnsTheQuote() {
        server.expect(requestTo("http://pricing.test/prices/9780134757599"))
                .andRespond(withSuccess(QUOTE_JSON, MediaType.APPLICATION_JSON));

        assertThat(service.quoteFluent("9780134757599")).map(PriceQuote::amount).contains(new BigDecimal("10.99"));
    }

    @Test
    void fluentClientHandles404WithoutAnException() {
        server.expect(requestTo("http://pricing.test/prices/9780000000000")).andRespond(withResourceNotFound());

        assertThat(service.quoteFluent("9780000000000")).isEmpty();
    }

    /** Most services explain a 404 in a JSON body; that body is not a quote. */
    @ParameterizedTest
    @ValueSource(strings = {MediaType.APPLICATION_PROBLEM_JSON_VALUE, MediaType.TEXT_HTML_VALUE})
    void bothClientsIgnoreTheBodyOfA404(String contentType) {
        server.expect(ExpectedCount.twice(), requestTo("http://pricing.test/prices/9780000000000"))
                .andRespond(withResourceNotFound().contentType(MediaType.parseMediaType(contentType))
                        .body("{\"title\":\"Not Found\",\"status\":404}"));

        assertThat(service.quote("9780000000000")).isEmpty();
        assertThat(service.quoteFluent("9780000000000")).isEmpty();
    }

    @Test
    void fluentClientRejectsOther4xx() {
        server.expect(requestTo("http://pricing.test/prices/bad")).andRespond(withStatus(HttpStatus.BAD_REQUEST));

        assertThatThrownBy(() -> service.quoteFluent("bad")).isInstanceOf(RestClientResponseException.class)
                .hasMessageContaining("400");
    }
}
