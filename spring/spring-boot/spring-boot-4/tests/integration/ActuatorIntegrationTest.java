package integration;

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

import support.PricingServerExtension;

/**
 * Actuator in Boot 4: health groups with the liveness/readiness probes on by default, the custom
 * {@code CatalogHealthIndicator}, and the 4.1 "process" info contributor.
 *
 * <p>The tests live outside the application package, so {@code classes} names the
 * {@code @SpringBootApplication} explicitly instead of relying on the upward package search.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@SpringBootTest(classes = SpringBoot4TutorialApplication.class, webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
class ActuatorIntegrationTest {

    @Autowired
    private RestTestClient client;

    /** Same properties as the other Boot tests, so the cached context is reused. */
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PricingServerExtension.register(registry);
    }

    /** The custom indicator appears under its bean name minus "HealthIndicator". */
    @Test
    void healthIncludesCatalogComponent() {
        client.get().uri("/actuator/health").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("UP")
                .jsonPath("$.components.catalog.details.books").isEqualTo(5);
    }

    /** Probes are on by default in Boot 4, not only on Kubernetes. */
    @Test
    void livenessAndReadinessGroupsExist() {
        client.get().uri("/actuator/health/liveness").exchange()
                .expectStatus().isOk().expectBody().jsonPath("$.status").isEqualTo("UP");
        client.get().uri("/actuator/health/readiness").exchange()
                .expectStatus().isOk().expectBody().jsonPath("$.status").isEqualTo("UP");
    }

    /** management.info.process.enabled / java.enabled feed /actuator/info. */
    @Test
    void infoShowsProcessAndJava() {
        client.get().uri("/actuator/info").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.process.pid").exists()
                .jsonPath("$.java.version").exists();
    }

    /** Only health and info are exposed over HTTP. */
    @Test
    void otherEndpointsAreNotExposed() {
        client.get().uri("/actuator/beans").exchange().expectStatus().isNotFound();
    }
}
