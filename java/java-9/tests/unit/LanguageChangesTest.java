package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java9.interfaceprivatemethods.PrivateInterfaceMethodsExample;
import com.tutorials.java9.interfaceprivatemethods.PrivateInterfaceMethodsExample.AuditLog;
import com.tutorials.java9.projectcoin.ProjectCoinExample;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the Java 9 language changes (JEP 213): private interface methods and the
 * "milling Project Coin" fixes (try-with-resources on effectively final variables, diamond
 * with anonymous classes, {@code @SafeVarargs} on private methods).
 *
 * <p>The compile-time half of these rules (what javac now accepts or rejects) is covered by
 * {@code integration.CompilerChecksIntegrationTest}; here we check the runtime behaviour.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class LanguageChangesTest {

    @Test
    void defaultMethodsShareAPrivateHelper() {
        List<String> sink = new ArrayList<>();
        AuditLog log = AuditLog.into(sink);
        log.info("a\nb ");
        log.warn(null);
        assertEquals(List.of("[INFO] a b", "[WARN] (null)"), sink);
    }

    @Test
    void privateMethodsAreNotPartOfTheContract() {
        List<String> methods = PrivateInterfaceMethodsExample.declaredMethods();
        assertTrue(methods.contains("format:private"), methods.toString());
        assertTrue(methods.contains("sanitize:private static"), methods.toString());
        assertEquals("a b", AuditLog.clean(" a\nb "));
    }

    @Test
    void tryWithResourcesClosesExistingVariablesInReverseOrder() {
        assertEquals(List.of("open first", "open second", "use first", "use second", "close second", "close first"),
                ProjectCoinExample.tryWithExistingResources());
    }

    @Test
    void tryWithResourcesOnAParameterClosesIt() throws IOException {
        boolean[] closed = {false};
        InputStream in = new ByteArrayInputStream("coin".getBytes(StandardCharsets.UTF_8)) {
            @Override
            public void close() {
                closed[0] = true;
            }
        };
        assertEquals("coin", ProjectCoinExample.readAndClose(in));
        assertTrue(closed[0]);
    }

    @Test
    void diamondWithAnonymousComparator() {
        assertEquals(List.of("java", "scala", "kotlin", "groovy"),
                ProjectCoinExample.sortByLastChar(Arrays.asList("java", "kotlin", "scala", "groovy")));
        assertEquals(List.of(), ProjectCoinExample.sortByLastChar(new ArrayList<>()));
    }

    @Test
    void safeVarargsOnPrivateMethod() {
        assertEquals("[1, 2, 3] count=3", ProjectCoinExample.safeVarargs());
    }

    @Test
    void trackedResourceLogsItsLifecycle() {
        List<String> events = new ArrayList<>();
        // Java 9 form: the resource exists before the try and is only named in its header.
        ProjectCoinExample.TrackedResource r = new ProjectCoinExample.TrackedResource("r", events);
        try (r) {
            r.use();
        }
        assertEquals(List.of("open r", "use r", "close r"), events);
    }
}
