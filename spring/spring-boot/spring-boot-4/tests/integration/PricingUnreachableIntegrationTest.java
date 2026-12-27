package integration;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;

import com.tutorials.springboot4.SpringBoot4TutorialApplication;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;

/**
 * A pricing service that is not running: every connection is refused. No HTTP answer exists, so the
 * client throws {@code ResourceAccessException} instead of {@code HttpServerErrorException}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@SpringBootTest(classes = SpringBoot4TutorialApplication.class, webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
class PricingUnreachableIntegrationTest {

    /** Bound but never listening: the port stays ours and the kernel refuses every connection to it. */
    private static final Socket RESERVED = reservePort();

    @Autowired
    private RestTestClient client;

    private static Socket reservePort() {
        try {
            Socket socket = new Socket();
            socket.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
            return socket;
        } catch (IOException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** Points the pricing group at the port nobody listens on. */
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.http.serviceclient.pricing.base-url",
                () -> "http://127.0.0.1:" + RESERVED.getLocalPort());
    }

    @AfterAll
    static void releasePort() throws IOException {
        RESERVED.close();
    }

    /** Refused three times: the 502 problem of the lesson, not a plain 500. */
    @Test
    void refusedConnectionBecomes502() {
        client.get().uri("/api/books/1/price").exchange()
                .expectStatus().isEqualTo(502)
                .expectBody()
                .jsonPath("$.title").isEqualTo("Pricing service unavailable")
                .jsonPath("$.detail").isEqualTo("The pricing service gave no usable answer");
    }
}
