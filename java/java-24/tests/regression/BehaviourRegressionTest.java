package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java24.gatherers.GatherersExample;
import com.tutorials.java24.jvmfeatures.JvmFeaturesExample;
import com.tutorials.java24.postquantum.PostQuantumCryptoExample;
import com.tutorials.java24.securitymanager.SecurityManagerExample;
import com.tutorials.java24.support.JavaLauncher;
import java.lang.classfile.ClassFile;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.List;
import java.util.stream.Gatherers;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Regression suite, part 2: named tests that pin behaviour which Java 24 introduced or changed,
 * or which is easy to break when code is refactored. Each name says what it guards, so a failure
 * report reads like a sentence.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BehaviourRegressionTest {

    @Test
    void streamGatherIsStandardApiSinceJava24() throws Exception {
        // Stream.gather moved out of preview: it is a normal public method now.
        assertEquals(Stream.class, Stream.class.getMethod("gather", java.util.stream.Gatherer.class).getDeclaringClass());
    }

    @Test
    void mapConcurrentPreservesEncounterOrder() {
        List<String> result = GatherersExample.mapConcurrently(List.of(3, 2, 1), 3, n -> {
            try {
                Thread.sleep(n * 20L); // the first element finishes last
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "#" + n;
        });
        assertEquals(List.of("#3", "#2", "#1"), result);
    }

    @Test
    void windowFixedNeverDropsTheIncompleteLastWindow() {
        assertEquals(List.of(List.of(1, 2), List.of(3)), Stream.of(1, 2, 3).gather(Gatherers.windowFixed(2)).toList());
    }

    @Test
    void classFileApiIsInJavaLangClassfile() {
        // The final package name (it was jdk.internal.classfile before the previews).
        assertEquals("java.lang.classfile", ClassFile.class.getPackageName());
        assertEquals("java.base", ClassFile.class.getModule().getName());
    }

    @Test
    void mlKemAndMlDsaDefaultsAreTheMiddleParameterSets() throws Exception {
        assertEquals("ML-KEM-768", PostQuantumCryptoExample.parameterSetOf(KeyPairGenerator.getInstance("ML-KEM").generateKeyPair().getPublic()));
        assertEquals("ML-DSA-65", PostQuantumCryptoExample.parameterSetOf(KeyPairGenerator.getInstance("ML-DSA").generateKeyPair().getPublic()));
    }

    @Test
    void setSecurityManagerAlwaysThrowsSinceJava24() {
        assertTrue(SecurityManagerExample.tryToInstall().startsWith("UnsupportedOperationException"));
    }

    @Test
    void securityManagerSwitchStopsTheJvmSinceJava24() {
        assertEquals(1, JavaLauncher.run("-Djava.security.manager", "-version").exitCode());
    }

    @Test
    void nonGenerationalZgcSwitchIsIgnoredWithAWarning() {
        JavaLauncher.Result result = JvmFeaturesExample.zgcNonGenerational();
        assertEquals(0, result.exitCode());
        assertTrue(result.stderr().contains("Ignoring option ZGenerational"));
    }

    @Test
    void zgcIsAlwaysGenerationalNow() {
        JavaLauncher.Result result = JvmFeaturesExample.printFlags(List.of("-XX:+UseZGC"));
        assertEquals("true", JvmFeaturesExample.flagValue(result.stdout(), "UseZGC").orElseThrow());
    }

    @Test
    void processWaitForDurationRejectsNull() throws Exception {
        Process process = new ProcessBuilder(JavaLauncher.javaExecutable(), "-version")
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            assertThrows(NullPointerException.class, () -> process.waitFor((Duration) null));
        } finally {
            process.waitFor();
        }
    }

    @Test
    void readerOfCanBeClosedTwiceButNotReadAfterClose() throws Exception {
        // Closeable contract: a second close() has no effect; reading after close is an error.
        java.io.Reader reader = java.io.Reader.of("abc");
        reader.close();
        reader.close();
        assertThrows(java.io.IOException.class, reader::read);
    }
}
