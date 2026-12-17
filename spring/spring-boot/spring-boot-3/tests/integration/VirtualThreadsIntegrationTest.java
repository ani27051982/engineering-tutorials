package integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.tutorials.springboot3.SpringBoot3TutorialApplication;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;

/**
 * One property, {@code spring.threads.virtual.enabled}, decides whether Tomcat and {@code @Async}
 * use virtual threads. Two nested test classes start the app with the property on and off.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class VirtualThreadsIntegrationTest {

    /** application.yml turns virtual threads on. */
    @Nested
    @SpringBootTest(classes = SpringBoot3TutorialApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
    class Enabled {

        @Autowired
        private TestRestTemplate http;

        @Test
        void requestAndAsyncWorkRunOnVirtualThreads() {
            JsonNode threads = http.getForObject("/api/runtime/threads", JsonNode.class);

            assertThat(threads.at("/request/virtual").asBoolean()).isTrue();
            assertThat(threads.at("/request/threadName").asText()).startsWith("tomcat-handler-");
            assertThat(threads.at("/async/virtual").asBoolean()).isTrue();
        }
    }

    /** Explicitly switched off: classic platform-thread pools. */
    @Nested
    @SpringBootTest(classes = SpringBoot3TutorialApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
            properties = "spring.threads.virtual.enabled=false")
    class Disabled {

        @Autowired
        private TestRestTemplate http;

        @Test
        void requestAndAsyncWorkRunOnPlatformThreads() {
            JsonNode threads = http.getForObject("/api/runtime/threads", JsonNode.class);

            assertThat(threads.at("/request/virtual").asBoolean()).isFalse();
            assertThat(threads.at("/request/threadName").asText()).startsWith("http-nio-");
            assertThat(threads.at("/async/virtual").asBoolean()).isFalse();
            assertThat(threads.at("/async/threadName").asText()).startsWith("task-");
        }
    }
}
