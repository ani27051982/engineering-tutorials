package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.net.http.HttpClient;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.Arrays;
import java.util.UUID;
import javax.crypto.Cipher;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Regression suite, part 2: small, named facts about Java 26 behaviour that code may depend on.
 * Each test name states the behaviour; if a future JDK changes it, the failing name says what.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BehaviourRegressionTest {

    @Test
    void appletPackageNoLongerExistsInJavaDesktop() {
        assertFalse(ModuleLayer.boot().findModule("java.desktop").orElseThrow().getPackages().contains("java.applet"));
    }

    @Test
    void threadHasNoStopMethodAtAll() {
        assertTrue(Arrays.stream(Thread.class.getMethods()).map(Method::getName).noneMatch("stop"::equals));
    }

    @Test
    void byteOrderToStringIsStillTheConstantName() {
        // Code that printed ByteOrder.BIG_ENDIAN before Java 26 keeps the same text.
        assertEquals("BIG_ENDIAN", ByteOrder.BIG_ENDIAN.toString());
        assertEquals("LITTLE_ENDIAN", ByteOrder.LITTLE_ENDIAN.toString());
        assertEquals(ByteOrder.BIG_ENDIAN, ByteOrder.valueOf("BIG_ENDIAN"));
    }

    @Test
    void durationMaxIsTheValueOldCodeSpelledOut() {
        assertEquals(Duration.ofSeconds(Long.MAX_VALUE, 999_999_999), Duration.MAX);
        assertEquals(Duration.ofSeconds(Long.MIN_VALUE), Duration.MIN);
    }

    @Test
    void uuidOfEpochMillisRejectsTimestampsBeyond48Bits() {
        assertThrows(IllegalArgumentException.class, () -> UUID.ofEpochMillis(1L << 48));
        assertEquals(7, UUID.ofEpochMillis((1L << 48) - 1).version());
    }

    @Test
    void suiteRunsOnJdk26() {
        // Guards against running this folder on another JDK by mistake (see .java-version).
        assertEquals(26, Runtime.version().feature());
    }

    @Test
    void http2IsStillTheDefaultClientVersion() {
        try (HttpClient client = HttpClient.newHttpClient()) {
            assertEquals(HttpClient.Version.HTTP_2, client.version());
        }
    }

    @Test
    void processIsAutoCloseable() {
        assertTrue(AutoCloseable.class.isAssignableFrom(Process.class));
    }

    @Test
    void hpkeIsAStandardCipherName() throws Exception {
        assertEquals("HPKE", Cipher.getInstance("HPKE").getAlgorithm());
    }
}
