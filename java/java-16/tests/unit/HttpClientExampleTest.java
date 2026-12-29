package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java16.httpclient.HttpClientExample;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Flow;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link HttpClientExample} that need no network: the copy builder and the
 * concatenated body publisher.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class HttpClientExampleTest {

    private final URI target = URI.create("http://localhost/x");

    @Test
    void copyDropsOnlyAuthorization() {
        HttpRequest copy = HttpClientExample.copyWithoutCredentials(
                HttpClientExample.original(target, "b"), URI.create("http://other/y"));
        assertFalse(copy.headers().firstValue("Authorization").isPresent());
        assertEquals(List.of("abc-123"), copy.headers().allValues("X-Trace"));
        assertEquals("http://other/y", copy.uri().toString());
        assertEquals("POST", copy.method());
    }

    @Test
    void copyKeepsTimeoutAndBody() {
        HttpRequest original = HttpRequest.newBuilder(target).timeout(Duration.ofSeconds(3))
                .PUT(HttpRequest.BodyPublishers.ofString("12345")).build();
        HttpRequest copy = HttpRequest.newBuilder(original, (n, v) -> true).build();
        assertEquals(original.timeout(), copy.timeout());
        assertEquals("PUT", copy.method());
        assertEquals(5, copy.bodyPublisher().orElseThrow().contentLength());
    }

    @Test
    void copyFilterCanDropEverything() {
        HttpRequest copy = HttpRequest.newBuilder(HttpClientExample.original(target, "b"), (n, v) -> false).build();
        assertTrue(copy.headers().map().isEmpty());
    }

    @Test
    void concatSumsLengthsAndKeepsOrder() {
        HttpRequest.BodyPublisher body = HttpClientExample.concatenated("ab", "", "cde");
        assertEquals(5, body.contentLength());
        assertEquals("abcde", HttpClientExample.drain(body));
    }

    @Test
    void concatOfNothingIsEmpty() {
        HttpRequest.BodyPublisher body = HttpClientExample.concatenated();
        assertEquals(0, body.contentLength());
        assertEquals("", HttpClientExample.drain(body));
    }

    /** A publisher that fails half-way must not look like a complete, shorter body. */
    @Test
    void drainReportsAnError() {
        Flow.Publisher<ByteBuffer> failing = subscriber -> {
            subscriber.onSubscribe(new Flow.Subscription() {
                @Override
                public void request(long n) {
                }

                @Override
                public void cancel() {
                }
            });
            subscriber.onNext(ByteBuffer.wrap("part".getBytes(StandardCharsets.UTF_8)));
            subscriber.onError(new IllegalStateException("connection lost"));
        };
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> HttpClientExample.drain(HttpRequest.BodyPublishers.fromPublisher(failing)));
        assertEquals("connection lost", e.getCause().getMessage());
    }

    /** An interrupted caller does not wait for a publisher that never finishes, and stays interrupted. */
    @Test
    void drainGivesUpWhenInterrupted() {
        Flow.Publisher<ByteBuffer> silent = subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
            @Override
            public void request(long n) {
            }

            @Override
            public void cancel() {
            }
        });
        Thread.currentThread().interrupt();
        try {
            assertThrows(IllegalStateException.class,
                    () -> HttpClientExample.drain(HttpRequest.BodyPublishers.fromPublisher(silent)));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted(); // leave the JUnit thread clean
        }
    }

    /** Without a timeout a server that never answers would block send() for ever; the copy keeps it. */
    @Test
    void requestAndCopyHaveATimeout() {
        HttpRequest original = HttpClientExample.original(target, "b");
        assertTrue(original.timeout().isPresent());
        assertEquals(original.timeout(),
                HttpClientExample.copyWithoutCredentials(original, URI.create("http://other/y")).timeout());
    }

    /** A long body arrives in several buffers, and a two-byte character may be cut between two of them. */
    @Test
    void drainKeepsCharactersThatAreSplitBetweenBuffers() {
        String text = "x" + "\u00e9".repeat(20_000);
        assertEquals(text, HttpClientExample.drain(HttpRequest.BodyPublishers.ofString(text)));
    }
}
