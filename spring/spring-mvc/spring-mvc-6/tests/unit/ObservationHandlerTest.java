package unit;

import com.tutorials.springmvc6.observability.RecentRequests;
import com.tutorials.springmvc6.observability.RequestRecord;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.server.observation.DefaultServerRequestObservationConvention;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit test for the {@link RecentRequests} observation handler: drives one
 * {@code http.server.requests} observation by hand, the way {@code ServerHttpObservationFilter}
 * does, and checks what the handler recorded.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ObservationHandlerTest {

    @Test
    void recordsLowCardinalityKeyValuesOfAFinishedRequest() {
        RecentRequests handler = new RecentRequests();
        ObservationRegistry registry = ObservationRegistry.create();
        registry.observationConfig().observationHandler(handler);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/books/7");
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(404);
        ServerRequestObservationContext context = new ServerRequestObservationContext(request, response);
        context.setPathPattern("/api/books/{id}"); // what Spring MVC sets after matching

        Observation.createNotStarted(new DefaultServerRequestObservationConvention(), () -> context, registry)
                .start().stop();

        assertThat(handler.snapshot()).containsExactly(new RequestRecord("GET", "/api/books/{id}", "404", "CLIENT_ERROR"));
    }

    @Test
    void ignoresOtherKindsOfObservations() {
        assertThat(new RecentRequests().supportsContext(new Observation.Context())).isFalse();
    }
}
