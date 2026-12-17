package integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.tutorials.springboot3.SpringBoot3TutorialApplication;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;

/**
 * The Observation API end to end: the lookup observation becomes a timer metric in Actuator, tagged
 * with the low-cardinality key values (but never the high-cardinality book id).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@SpringBootTest(classes = SpringBoot3TutorialApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "catalog.seed=true")
class ObservabilityIntegrationTest {

    @Autowired
    private TestRestTemplate http;

    @Test
    void lookupsAreTimedAndTaggedByOutcome() {
        http.getForObject("/api/books/1", String.class);
        http.getForObject("/api/books/999", String.class);

        JsonNode metric = http.getForObject("/actuator/metrics/catalog.book.lookup", JsonNode.class);

        assertThat(metric.at("/measurements/0/statistic").asText()).isEqualTo("COUNT");
        assertThat(metric.at("/measurements/0/value").asDouble()).isGreaterThanOrEqualTo(2.0);
        assertThat(metric.get("availableTags").findValuesAsText("tag")).contains("outcome", "application", "error")
                .doesNotContain("book.id");
    }

    @Test
    void httpServerRequestsAreObservedByBoot() {
        http.getForObject("/api/books", String.class);

        JsonNode metric = http.getForObject("/actuator/metrics/http.server.requests?tag=uri:/api/books", JsonNode.class);

        assertThat(metric.at("/measurements/0/value").asDouble()).isPositive();
    }
}
