package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import com.tutorials.java11.httpclient.HttpClientExample;
import com.tutorials.java11.nestmates.NestmatesExample;
import com.tutorials.java11.removals.RemovalsExample;
import java.io.IOException;
import java.io.Reader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Regression suite, part 2: named tests that pin behaviour which is easy to get wrong or which
 * Java 11 changed. Each test name says what it guards.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BehaviourRegressionTest {

    /** The JDK this module targets: the golden files and these checks assume Java 11. */
    @Test
    void runsOnJava11() {
        assertEquals(11, Runtime.version().feature());
    }

    /** strip() is Unicode-aware, trim() is not: do not "simplify" one into the other. */
    @Test
    void stripRemovesUnicodeWhitespaceButTrimDoesNot() {
        assertEquals("x", "\u2003x\u2003".strip());
        assertEquals("\u2003x\u2003", "\u2003x\u2003".trim());
    }

    /** lines() drops the terminator of the last line instead of producing a trailing "". */
    @Test
    void linesDoesNotProduceTrailingEmptyLine() {
        assertEquals(List.of("a", "b"), "a\nb\n".lines().collect(Collectors.toList()));
        assertEquals(List.of("a", "b", ""), Arrays.asList("a\nb\n\n".split("\n", -1)).subList(0, 3));
    }

    /** repeat(-1) must fail loudly. */
    @Test
    void repeatWithNegativeCountThrows() {
        assertThrows(IllegalArgumentException.class, () -> "a".repeat(-1));
    }

    /** readString must not silently replace undecodable bytes with U+FFFD. */
    @Test
    void readStringRejectsMalformedInputInsteadOfReplacing(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("latin1.txt");
        Files.write(file, new byte[] {'c', 'a', 'f', (byte) 0xE9}); // "café" in ISO-8859-1
        assertThrows(MalformedInputException.class, () -> Files.readString(file));
    }

    /** writeString always defaults to UTF-8, whatever file.encoding says. */
    @Test
    void writeStringDefaultsToUtf8(@TempDir Path dir) throws IOException {
        Path file = Files.writeString(dir.resolve("e.txt"), "é");
        assertEquals(2, Files.size(file));
    }

    /** isEmpty() is exactly !isPresent(). */
    @Test
    void optionalIsEmptyIsNegationOfIsPresent() {
        assertTrue(Optional.empty().isEmpty());
        assertFalse(Optional.of(1).isEmpty());
    }

    /** asMatchPredicate needs a whole-string match; asPredicate does not. */
    @Test
    void asMatchPredicateRequiresWholeStringMatch() {
        Pattern digits = Pattern.compile("\\d+");
        assertFalse(digits.asMatchPredicate().test("a1"));
        assertTrue(digits.asPredicate().test("a1"));
    }

    /** Since JEP 181, reflection between nestmates needs no setAccessible. */
    @Test
    void nestmatePrivateReflectionNeedsNoSetAccessible() throws Exception {
        assertEquals("secret #42", NestmatesExample.Inner.callHostPrivately());
    }

    /** javac no longer emits access$ bridge methods for nestmate private access. */
    @Test
    void noSyntheticAccessorsBetweenNestmates() {
        assertEquals(List.of(), NestmatesExample.syntheticAccessors(NestmatesExample.class));
    }

    /** JAXB and CORBA are not part of the JDK since Java 11. */
    @Test
    void javaEeAndCorbaModulesRemovedSinceJava11() {
        assertFalse(RemovalsExample.isAvailable("javax.xml.bind.JAXBContext"));
        assertFalse(RemovalsExample.isAvailable("org.omg.CORBA.ORB"));
    }

    /** HttpClient prefers HTTP/2 unless told otherwise. */
    @Test
    void httpClientDefaultsToHttp2() {
        assertEquals(HttpClient.Version.HTTP_2, HttpClient.newHttpClient().version());
    }

    /** An HTTP error status is returned as a response; nothing is thrown. */
    @Test
    void httpClientDoesNotThrowOnErrorStatus() throws Exception {
        HttpServer server = HttpClientExample.startServer();
        try {
            assertEquals(404, HttpClientExample.get(HttpClientExample.newClient(),
                    HttpClientExample.baseUri(server).resolve("/absent")).statusCode());
        } finally {
            server.stop(0);
        }
    }

    /** HttpRequest.timeout ends when the headers arrive (until Java 26): a body that stalls is not covered. */
    @Test
    void requestTimeoutDoesNotCoverTheBody() throws Exception {
        CountDownLatch headersArrived = new CountDownLatch(1);
        CountDownLatch sendBody = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(200, 4);
            exchange.getResponseBody().flush(); // the headers are on their way, the body is not
            try {
                sendBody.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.getResponseBody().write("late".getBytes(StandardCharsets.UTF_8));
            exchange.close();
        });
        server.start();
        try {
            HttpRequest request = HttpRequest.newBuilder(HttpClientExample.baseUri(server))
                    .timeout(Duration.ofSeconds(5)).build();
            CompletableFuture<HttpResponse<String>> response = HttpClientExample.newClient()
                    .sendAsync(request, info -> {
                        headersArrived.countDown();
                        return HttpResponse.BodySubscribers.ofString(StandardCharsets.UTF_8);
                    });
            assertTrue(headersArrived.await(30, TimeUnit.SECONDS));
            // Once the request timeout has passed the call is still waiting. get(time, unit) does cover the body.
            assertThrows(TimeoutException.class, () -> response.get(6, TimeUnit.SECONDS));
            sendBody.countDown();
            assertEquals("late", response.get(30, TimeUnit.SECONDS).body());
        } finally {
            sendBody.countDown();
            server.stop(0);
        }
    }

    /** strip() and isBlank() use Character.isWhitespace, which leaves out the non-breaking spaces. */
    @Test
    void stripKeepsANonBreakingSpace() {
        assertEquals("\u00a0x\u00a0", "\u00a0x\u00a0".strip());
        assertFalse("\u00a0".isBlank());
    }

    /** TimeUnit.convert(Duration) saturates instead of overflowing. */
    @Test
    void timeUnitConvertSaturatesInsteadOfOverflowing() {
        assertEquals(Long.MAX_VALUE, TimeUnit.NANOSECONDS.convert(Duration.ofSeconds(Long.MAX_VALUE)));
    }

    /** Null streams behave like real ones after close(). */
    @Test
    void nullReaderThrowsAfterClose() throws IOException {
        Reader reader = Reader.nullReader();
        reader.close();
        assertThrows(IOException.class, reader::read);
    }

    /** TLS 1.3 is enabled by default in the client protocols. */
    @Test
    void tls13EnabledByDefault() throws Exception {
        assertTrue(Arrays.asList(SSLContext.getDefault().getDefaultSSLParameters().getProtocols()).contains("TLSv1.3"));
    }

    /** Unicode 10 data: U+20BF is known. */
    @Test
    void unicode10BitcoinSignIsDefined() {
        assertTrue(Character.isDefined(0x20BF));
    }
}
