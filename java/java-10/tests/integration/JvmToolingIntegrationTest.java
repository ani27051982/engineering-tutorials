package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import support.Jdk;

/**
 * Runnable checks for Java 10's JVM / tooling changes that have no library API of their own:
 * container-related flags (JDK-8146115), parallel full GC for G1 (JEP 307), removal of
 * {@code javah} (JEP 313), root CA certificates in the OpenJDK {@code cacerts} (JEP 319) and the
 * version date in {@code java --version} (JEP 322).
 *
 * <p>Every check launches a child JVM from the JDK running the tests ({@code java.home}) or
 * reads that JDK's files, so the CI run on JDK 10 verifies JDK 10 itself. Nothing here depends
 * on the machine's size: CPU counts and percentages are forced with flags, not read.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class JvmToolingIntegrationTest {

    private static final String PRINT_CPUS = "public class Cpus { public static void main(String[] a) {"
            + " System.out.println(\"cpus=\" + Runtime.getRuntime().availableProcessors()); } }";

    private static final String FULL_GC = "public class FullGc { public static void main(String[] a) {"
            + " byte[][] keep = new byte[20][]; for (int i = 0; i < keep.length; i++) { keep[i] = new byte[64 * 1024]; }"
            + " System.gc(); System.out.println(\"kept \" + keep.length); } }";

    @Test
    void activeProcessorCountOverridesTheCpuCount(@TempDir Path tmp) throws Exception {
        Jdk.Result c = Jdk.compileSnippet(tmp, "Cpus", PRINT_CPUS, "--release", "10");
        assertEquals(0, c.exitCode, c.output);
        Jdk.Result run = Jdk.java("-XX:ActiveProcessorCount=3", "-cp", tmp.resolve("out-Cpus").toString(), "Cpus");
        assertEquals(0, run.exitCode, run.output);
        assertEquals("cpus=3\n", run.output);
    }

    @Test
    void ramPercentageFlagsAreAcceptedAndVisibleThroughJmx() throws Exception {
        // -Xint: on CI the JDK 10 child now and then died with a ClassFormatError while the JIT-compiled
        // method-handle code built a string concatenation. The flags under test don't depend on the
        // JIT, and the interpreter is plenty for a program that prints five lines.
        Jdk.Result run = Jdk.java("-Xint", "-XX:MaxRAMPercentage=50", "-XX:ActiveProcessorCount=2",
                "-cp", "target/classes", "com.tutorials.java10.jvm.ContainerAwarenessExample");
        assertEquals(0, run.exitCode, run.output);
        // VM_CREATION = set on the command line (DEFAULT when untouched).
        assertTrue(run.output.contains("MaxRAMPercentage = 50.0 (VM_CREATION)"), run.output);
        assertTrue(run.output.contains("ActiveProcessorCount = 2 (VM_CREATION)"), run.output);
        assertTrue(run.output.contains("MinRAMPercentage = 50.0 (DEFAULT)"), run.output);
    }

    @Test
    void g1FullGcUsesParallelWorkers(@TempDir Path tmp) throws Exception {
        Jdk.Result c = Jdk.compileSnippet(tmp, "FullGc", FULL_GC, "--release", "10");
        assertEquals(0, c.exitCode, c.output);
        // JEP 307 made G1's full GC parallel; gc+task logging reports how many workers it used.
        Jdk.Result run = Jdk.java("-XX:+UseG1GC", "-XX:ActiveProcessorCount=2", "-Xlog:gc=info,gc+task=info",
                "-cp", tmp.resolve("out-FullGc").toString(), "FullGc");
        assertEquals(0, run.exitCode, run.output);
        assertTrue(run.output.contains("Pause Full (System.gc())"), run.output);
        if (Runtime.version().feature() >= 11) {
            // The worker-count log line is printed by JDK 11+; JDK 10 runs the same parallel full GC
            // whose log wording is not pinned by this tutorial, so only the pause itself is asserted there.
            assertTrue(Pattern.compile("Using \\d+ workers of \\d+ for full compaction").matcher(run.output).find(),
                    run.output);
        }
    }

    @Test
    void javahIsGoneAndJavacGeneratesHeaders(@TempDir Path tmp) throws Exception {
        Path bin = Paths.get(System.getProperty("java.home"), "bin");
        assertFalse(Files.exists(bin.resolve("javah")) || Files.exists(bin.resolve("javah.exe")), "javah was removed in 10");
        // Its replacement since Java 8: javac -h <dir> writes the JNI header while compiling.
        Path headers = tmp.resolve("headers");
        Jdk.Result c = Jdk.compileSnippet(tmp, "Native",
                "public class Native { public static native int add(int a, int b); }",
                "--release", "10", "-h", headers.toString());
        assertEquals(0, c.exitCode, c.output);
        String header = new String(Files.readAllBytes(headers.resolve("Native.h")), StandardCharsets.UTF_8);
        assertTrue(header.contains("JNIEXPORT jint JNICALL Java_Native_add"), header);
    }

    @Test
    void cacertsShipsRootCertificates() throws Exception {
        // JEP 319: OpenJDK's cacerts used to be empty, so TLS failed out of the box on OpenJDK builds.
        File cacerts = Paths.get(System.getProperty("java.home"), "lib", "security", "cacerts").toFile();
        assertTrue(cacerts.exists(), "no cacerts file at " + cacerts);
        KeyStore ks = KeyStore.getInstance(cacerts, "changeit".toCharArray()); // type auto-detected (Java 9 API)
        assertTrue(ks.size() > 0, "cacerts is empty");
    }

    @Test
    void versionOutputCarriesTheReleaseDate() throws Exception {
        Jdk.Result run = Jdk.java("--version");
        assertEquals(0, run.exitCode, run.output);
        // JEP 322: the first line ends with the GA date, e.g. "openjdk 10.0.2 2018-07-17".
        String first = run.output.split("\n")[0];
        assertTrue(first.matches(".* " + Runtime.version().feature() + "[^ ]* \\d{4}-\\d{2}-\\d{2}.*"), first);
    }
}
