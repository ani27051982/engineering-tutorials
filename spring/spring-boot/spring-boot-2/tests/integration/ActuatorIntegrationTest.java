package integration;

import com.tutorials.springboot2.SpringBoot2TutorialApplication;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * Actuator over real HTTP, with the four sample books seeded by the {@code CommandLineRunner}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@SpringBootTest(classes = SpringBoot2TutorialApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "catalog.seed=true")
class ActuatorIntegrationTest {

    @Autowired
    private TestRestTemplate http;

    @Test
    void healthShowsTheCustomCatalogComponent() {
        JsonNode health = http.getForObject("/actuator/health", JsonNode.class);

        assertThat(health.get("status").asText()).isEqualTo("UP");
        // Components are named after the bean minus "HealthIndicator"; db comes from Boot itself.
        assertThat(health.at("/components/catalog/status").asText()).isEqualTo("UP");
        assertThat(health.at("/components/catalog/details/books").asInt()).isEqualTo(4);
        assertThat(health.at("/components/db/status").asText()).isEqualTo("UP");
    }

    @Test
    void infoMergesPropertiesAndTheCustomContributor() {
        JsonNode info = http.getForObject("/actuator/info", JsonNode.class);

        assertThat(info.at("/app/name").asText()).isEqualTo("Book catalogue");
        assertThat(info.at("/catalog/loanPeriodDays").asInt()).isEqualTo(14);
    }

    @Test
    void customEndpointAndItsSelector() {
        assertThat(http.getForObject("/actuator/catalogstats", JsonNode.class).get("copies").asInt()).isEqualTo(10);
        assertThat(http.getForObject("/actuator/catalogstats/brian goetz", JsonNode.class).get("books").asInt()).isEqualTo(1);
    }

    @Test
    void endpointsThatAreNotExposedAreNotReachable() {
        // "beans" exists but is not in management.endpoints.web.exposure.include.
        ResponseEntity<String> response = http.getForEntity("/actuator/beans", String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }
}
