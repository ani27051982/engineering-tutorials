package integration;

import com.tutorials.springboot2.SpringBoot2TutorialApplication;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.tutorials.springboot2.scheduling.InventoryReportJob;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * The "demo" profile end to end: application-demo.yml overrides, the profile group that pulls in
 * "seed" (and with it the {@code CommandLineRunner}), the profile-specific bean and the scheduler.
 *
 * <p>The report interval is shortened through {@code properties} so the test needn't wait 30 seconds;
 * {@code @SpringBootTest(properties=...)} has a higher priority than the profile file.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@ActiveProfiles("demo")
@SpringBootTest(classes = SpringBoot2TutorialApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"catalog.report.interval=PT0.1S", "logging.level.org.hibernate.SQL=INFO"})
class DemoProfileIntegrationTest {

    @Autowired
    private TestRestTemplate http;

    @Autowired
    private InventoryReportJob job;

    @Test
    void profileFileGroupAndProfileBeanAreAllApplied() {
        JsonNode about = http.getForObject("/api/about", JsonNode.class);

        assertThat(about.get("name").asText()).isEqualTo("Demo Library");
        assertThat(about.get("welcome").asText()).isEqualTo("Hi! This is the Demo Library demo - have a look around.");
        assertThat(about.get("activeProfiles").toString()).contains("demo", "seed");
    }

    @Test
    void seederRanBecauseTheGroupActivatedSeed() {
        assertThat(http.getForObject("/api/books", JsonNode.class)).hasSize(4);
    }

    @Test
    void scheduledJobRunsInTheBackground() throws InterruptedException {
        // Poll instead of sleeping a fixed time: fast when the scheduler is fast, tolerant when the CI box is slow.
        long deadline = System.currentTimeMillis() + 10_000;
        while (job.runCount() < 2 && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        assertThat(job.runCount()).isGreaterThanOrEqualTo(2);
        assertThat(job.latest()).hasValueSatisfying(report -> assertThat(report.getBooks()).isEqualTo(4));
    }
}
