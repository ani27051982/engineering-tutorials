package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.SimpleFileServer;
import com.tutorials.java18.corereflection.MethodHandleReflection;
import com.tutorials.java18.finalization.CleanerInsteadOfFinalize;
import com.tutorials.java18.mathdivision.CeilingDivision;
import com.tutorials.java18.propertiesstore.ReproducibleProperties;
import com.tutorials.java18.smallapis.SmallApiAdditions;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;
import support.Jvm;

/**
 * Regression suite, part 2: named tests that pin behaviour Java 18 changed or that is easy to
 * break. Several start a fresh JVM because the option they test is read only at start-up.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BehaviourRegressionTest {

    private static final String CP = Jvm.mainClasses().toString();

    @Test
    void defaultCharsetIsUtf8SinceJava18() {
        assertEquals(StandardCharsets.UTF_8, Charset.defaultCharset());
    }

    @Test
    void fileEncodingCompatRestoresThePlatformDefault() {
        // -Dfile.encoding=COMPAT: the pre-18 rule, i.e. the default charset follows native.encoding.
        Jvm.Result result = Jvm.run("-Dfile.encoding=COMPAT", "-cp", CP,
                "com.tutorials.java18.utf8default.CharsetReport");
        assertEquals(0, result.exitCode, result.toString());
        String[] lines = result.stdout.split("\n");
        // line 0: default charset, line 1: native.encoding; they name the same charset.
        assertEquals(Charset.forName(lines[1]), Charset.forName(lines[0]), result.stdout);
    }

    @Test
    void fileEncodingUtf8IsTheSameAsNotSettingIt() {
        Jvm.Result result = Jvm.run("-Dfile.encoding=UTF-8", "-cp", CP,
                "com.tutorials.java18.utf8default.CharsetReport");
        assertTrue(result.stdout.startsWith("UTF-8\n"), result.toString());
    }

    @Test
    void objectFinalizeIsDeprecatedForRemoval() {
        assertTrue(CleanerInsteadOfFinalize.finalizeIsDeprecatedForRemoval());
    }

    @Test
    void finalizationCanBeDisabledAndCleanerKeepsWorking() {
        // --finalization=disabled is new in Java 18; Cleaner-based code must not notice it.
        Jvm.Result result = Jvm.run("--finalization=disabled", "-cp", CP,
                "com.tutorials.java18.finalization.CleanerInsteadOfFinalize");
        assertEquals(0, result.exitCode, result.toString());
        assertEquals(Golden.capture(CleanerInsteadOfFinalize::demo), result.stdout);
    }

    @Test
    void securityManagerIsDisallowedByDefault() {
        assertEquals("UnsupportedOperationException", SmallApiAdditions.trySetSecurityManager());
    }

    @Test
    void propertiesStoreWritesKeysInSortedOrder() {
        String stored = ReproducibleProperties.withoutDateComment(
                ReproducibleProperties.store(ReproducibleProperties.sample(), "h"));
        assertEquals("#h\napp.name=tutorial\ncache.size=128\ndb.url=jdbc\\:h2\\:mem\\:test\nserver.port=8080\n", stored);
    }

    @Test
    void propertiesDateCommentCanBePinnedOnTheCommandLine() {
        Jvm.Result result = Jvm.run("-Djava.properties.date=release-candidate", "-cp", CP,
                "com.tutorials.java18.propertiesstore.ReproducibleProperties");
        assertTrue(result.stdout.contains("pinned by -Djava.properties.date: #release-candidate"), result.toString());
    }

    @Test
    void ceilDivRoundsTowardPositiveInfinity() {
        assertEquals(-3, Math.ceilDiv(-7, 2));
        assertEquals(4, Math.ceilDiv(7, 2));
    }

    @Test
    void divideExactThrowsOnMinValueDividedByMinusOne() {
        assertThrows(ArithmeticException.class, () -> CeilingDivision.divideExact(Integer.MIN_VALUE, -1));
    }

    @Test
    void reflectionStillWrapsTargetExceptions() throws Exception {
        String result = MethodHandleReflection.describeFailure(MethodHandleReflection.construct(1), -1);
        assertTrue(result.startsWith("InvocationTargetException"), result);
    }

    @Test
    void simpleFileServerRejectsRelativeRoot() {
        assertThrows(IllegalArgumentException.class, () -> SimpleFileServer.createFileServer(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), Path.of("."),
                SimpleFileServer.OutputLevel.NONE));
    }

    @Test
    void simpleFileServerRejectsAFileAsRoot() throws Exception {
        Path file = Files.createTempFile("not-a-dir", ".txt");
        try {
            assertThrows(IllegalArgumentException.class, () -> SimpleFileServer.createFileHandler(file));
        } finally {
            Files.delete(file);
        }
    }

    @Test
    void httpServerHeadersRejectNullValuesSinceJava18() {
        assertThrows(NullPointerException.class, () -> Headers.of("X-Key", null));
    }
}
