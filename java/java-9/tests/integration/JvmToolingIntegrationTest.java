package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Jdk;

/**
 * Runnable checks for Java 9's JVM / tooling changes that have no library API: unified JVM
 * logging (JEP 158), G1 as a first-class collector (JEP 248), compact strings (JEP 254) and the
 * new launcher options of the module system (JEP 261), plus the JDK 9 version string (JEP 223).
 *
 * <p>Each test launches a child JVM from the same JDK ({@code java.home}) with the flag under
 * test and checks what it prints or that it starts. Nothing is assumed about the machine's
 * default collector, which depends on CPU and memory.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class JvmToolingIntegrationTest {

    @Test
    void unifiedLoggingReportsTheChosenCollector() throws Exception {
        // -Xlog:<tags>=<level> replaces the zoo of -XX:+PrintGC* flags.
        Jdk.Result r = Jdk.java("-XX:+UseG1GC", "-Xlog:gc=info", "-version");
        assertEquals(0, r.exitCode, r.output);
        assertTrue(r.output.contains("Using G1"), r.output);
    }

    @Test
    void unifiedLoggingRejectsUnknownTags() throws Exception {
        Jdk.Result r = Jdk.java("-Xlog:nosuchtag", "-version");
        assertTrue(r.exitCode != 0 || r.output.toLowerCase().contains("invalid"), r.output);
    }

    @Test
    void compactStringsCanBeSwitchedOff() throws Exception {
        // The flag exists since 9; turning it off changes memory use, never program results.
        Jdk.Result r = Jdk.java("-XX:-CompactStrings", "-version");
        assertEquals(0, r.exitCode, r.output);
    }

    @Test
    void versionOutputUsesTheNewScheme() throws Exception {
        Jdk.Result r = Jdk.java("--version"); // GNU-style long option, new in 9, prints to stdout
        assertEquals(0, r.exitCode, r.output);
        int feature = Runtime.version().major();
        assertTrue(r.output.contains(" " + feature), r.output);
        assertTrue(!r.output.contains("1." + feature + ".0"), "no more 1.x version numbers: " + r.output);
    }
}
