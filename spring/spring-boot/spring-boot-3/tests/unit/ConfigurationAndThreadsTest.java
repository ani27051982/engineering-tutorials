package unit;

import static org.assertj.core.api.Assertions.assertThat;

import com.tutorials.springboot3.config.CatalogProperties;
import com.tutorials.springboot3.virtualthreads.ThreadReport;
import java.net.URI;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/**
 * Record-based configuration properties (bound in a mini context) and the virtual-thread report.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ConfigurationAndThreadsTest {

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(CatalogProperties.class)
    static class Props {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(Props.class);

    @Test
    void recordDefaultsIncludingTheNestedRecord() {
        runner.run(context -> {
            CatalogProperties props = context.getBean(CatalogProperties.class);
            assertThat(props.name()).isEqualTo("City Library");
            assertThat(props.featuredAuthors()).isEmpty();
            assertThat(props.pricing().baseUrl()).isEqualTo(URI.create("http://localhost:8080/fake-pricing"));
            assertThat(props.pricing().timeout()).isEqualTo(Duration.ofSeconds(2));
        });
    }

    @Test
    void nestedKeysBindIntoTheNestedRecord() {
        runner.withPropertyValues("catalog.pricing.base-url=http://prices.internal", "catalog.pricing.timeout=500ms")
                .run(context -> {
                    CatalogProperties.Pricing pricing = context.getBean(CatalogProperties.class).pricing();
                    assertThat(pricing.baseUrl()).hasHost("prices.internal");
                    assertThat(pricing.timeout()).isEqualTo(Duration.ofMillis(500));
                });
    }

    @Test
    void nestedValidationFailsTheStartup() {
        runner.withPropertyValues("catalog.pricing.retries=-1")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().hasStackTraceContaining("retries"));
    }

    @Test
    void threadReportKnowsVirtualFromPlatformThreads() throws InterruptedException {
        AtomicReference<ThreadReport> seen = new AtomicReference<>();
        // Thread.ofVirtual() is the Java 21 builder for virtual threads.
        Thread.ofVirtual().name("demo-virtual").start(() -> seen.set(ThreadReport.current())).join();

        assertThat(seen.get()).isEqualTo(new ThreadReport(true, "demo-virtual"));
        assertThat(ThreadReport.current().virtual()).isFalse(); // JUnit runs on a platform thread
    }
}
