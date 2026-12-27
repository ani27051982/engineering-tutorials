package integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.tutorials.springboot3.SpringBoot3TutorialApplication;
import com.tutorials.springboot3.lifecycle.ShutdownAuditor;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Starts and stops the real application with {@link SpringApplication} (no test framework caching),
 * which is the only way to observe a full shutdown. Two things are checked:
 * the structured log format chosen by a property, and the lifecycle order on {@code close()}.
 *
 * <p>{@link OutputCaptureExtension} captures {@code System.out}, where the console appender writes.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@ExtendWith(OutputCaptureExtension.class)
class LoggingAndLifecycleIntegrationTest {

    private static ConfigurableApplicationContext start(String... args) {
        SpringApplication app = new SpringApplication(SpringBoot3TutorialApplication.class);
        return app.run(args);
    }

    @Test
    void customStructuredFormatWritesJsonLines(CapturedOutput output) {
        try (ConfigurableApplicationContext context = start("--server.port=0",
                "--logging.structured.format.console=com.tutorials.springboot3.logging.CatalogLogFormatter")) {
            assertThat(context.isActive()).isTrue();
        }
        // The shutdown log line of ShutdownAuditor, written by our formatter, with its key/value pair.
        assertThat(output.getOut()).contains(
                "{\"app\":\"spring-boot-3-tutorial\",\"level\":\"INFO\",\"logger\":\"" + ShutdownAuditor.class.getName()
                        + "\",\"message\":\"Catalogue stopped cleanly\",\"kv\":[\"phase=0\"]}");
    }

    @Test
    void builtInEcsFormatNeedsOnlyAProperty(CapturedOutput output) {
        try (ConfigurableApplicationContext context = start("--server.port=0", "--logging.structured.format.console=ecs")) {
            assertThat(context.isActive()).isTrue();
        }
        assertThat(output.getOut()).contains("\"ecs\":{\"version\":").contains("\"message\":\"Catalogue stopped cleanly\"");
    }

    @Test
    void closeStopsTheWebServerGracefullyAndThenOurLifecycleBean(CapturedOutput output) {
        ConfigurableApplicationContext context = start("--server.port=0");
        ShutdownAuditor auditor = context.getBean(ShutdownAuditor.class);
        int port = ((ServletWebServerApplicationContext) context).getWebServer().getPort();
        assertThat(port).isPositive();
        assertThat(auditor.isRunning()).isTrue();

        context.close();

        assertThat(auditor.events()).containsExactly("started", "stopped");
        assertThat(auditor.isRunning()).isFalse();
        assertThat(output.getOut()).containsSubsequence(
                "Commencing graceful shutdown", "Graceful shutdown complete", "Catalogue stopped cleanly");
    }
}
