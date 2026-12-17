package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Processes;

/**
 * Integration tests for the JVM-level changes of Java 23, each checked in a child JVM of the same
 * JDK (started from {@code java.home}) with the option under test:
 * <ul>
 *   <li>JEP 474: {@code -XX:+UseZGC} alone now selects generational ZGC;</li>
 *   <li>JEP 471: {@code --sun-misc-unsafe-memory-access=allow|warn|deny} controls what happens
 *       when code calls a deprecated {@code sun.misc.Unsafe} memory-access method.</li>
 * </ul>
 * The default value of the Unsafe option changed in Java 24 (allow, then warn), so these tests
 * always pass the value explicitly.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class JvmOptionsIntegrationTest {

    /** Class path of the compiled examples (Maven's output folder). */
    private static final String CLASSES = "target/classes";

    /**
     * This module is compiled with --enable-preview. The two probed classes use no preview
     * feature, so they would load without it, but every child JVM gets the flag anyway, like the
     * surefire JVM, so that no class on the class path can fail with "preview features not enabled".
     */
    private static final String PREVIEW = "--enable-preview";

    private static final String ZGC_EXAMPLE = "com.tutorials.java23.generationalzgcdefault.GenerationalZgcDefaultExample";

    private static final String UNSAFE_EXAMPLE = "com.tutorials.java23.unsafedeprecation.UnsafeDeprecationExample";

    /** The probe prints the collector names and then the classification. */
    @Test
    void useZgcIsGenerationalByDefault() throws Exception {
        Processes.Result result = Processes.run(Processes.javaCommand(
                PREVIEW, "-XX:+UseZGC", "-cp", CLASSES, ZGC_EXAMPLE, "--probe"));
        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(result.stdout().contains("ZGC Minor Cycles"), result.stdout());
        assertTrue(result.stdout().endsWith("generational ZGC\n"), result.stdout());
    }

    /** Without ZGC flags the default collector (G1) is used: the probe says so. */
    @Test
    void defaultCollectorIsNotZgc() throws Exception {
        Processes.Result result = Processes.run(Processes.javaCommand(PREVIEW, "-cp", CLASSES, ZGC_EXAMPLE, "--probe"));
        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(result.stdout().endsWith("not ZGC\n"), result.stdout());
    }

    /** "allow": the deprecated method works and nothing is printed about it. */
    @Test
    void unsafeAccessAllowedSilently() throws Exception {
        Processes.Result result = runUnsafeProbe("allow");
        assertEquals("allocateMemory/putLong/getLong/freeMemory ok: 42\n", result.stdout());
        assertFalse(result.stderr().contains("sun.misc.Unsafe"), result.stderr());
    }

    /** "warn": the call still works but the JVM names the method and the caller on stderr. */
    @Test
    void unsafeAccessWarns() throws Exception {
        Processes.Result result = runUnsafeProbe("warn");
        assertEquals("allocateMemory/putLong/getLong/freeMemory ok: 42\n", result.stdout());
        assertTrue(result.stderr().contains("sun.misc.Unsafe::allocateMemory"), result.stderr());
    }

    /** "deny": the method throws UnsupportedOperationException, so the memory is never touched. */
    @Test
    void unsafeAccessDenied() throws Exception {
        Processes.Result result = runUnsafeProbe("deny");
        assertEquals("denied: UnsupportedOperationException\n", result.stdout());
    }

    /**
     * Launches the Unsafe probe with one value of the new option.
     *
     * @param mode allow, warn, debug or deny
     * @return the child's result; its exit code is checked here
     * @throws Exception if the child cannot be started
     */
    private static Processes.Result runUnsafeProbe(String mode) throws Exception {
        List<String> command = Processes.javaCommand(PREVIEW,
                "--sun-misc-unsafe-memory-access=" + mode, "-cp", CLASSES, UNSAFE_EXAMPLE, "--probe");
        Processes.Result result = Processes.run(command);
        assertEquals(0, result.exitCode(), result.stderr());
        return result;
    }
}
