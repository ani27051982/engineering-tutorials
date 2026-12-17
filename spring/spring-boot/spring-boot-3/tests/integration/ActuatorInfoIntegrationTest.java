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
 * Newer Actuator contributors: Java runtime info and SSL bundle certificate info (Boot 3.4).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@SpringBootTest(classes = SpringBoot3TutorialApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ActuatorInfoIntegrationTest {

    @Autowired
    private TestRestTemplate http;

    @Test
    void infoDescribesTheJvmAndTheSslBundles() {
        JsonNode info = http.getForObject("/actuator/info", JsonNode.class);

        assertThat(info.at("/java/version").asText()).startsWith("21");
        assertThat(info.at("/ssl/bundles").findValuesAsText("name")).contains("catalog-client", "catalog-server");
    }

    @Test
    void healthIsUp() {
        assertThat(http.getForObject("/actuator/health", JsonNode.class).get("status").asText()).isEqualTo("UP");
    }
}
