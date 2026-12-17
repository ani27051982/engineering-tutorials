package regression.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.Joiner;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Regression suite for the Java 26 shape of the preview APIs: renames and removals relative to
 * the Java 25 previews, so code ported from the java-25 folder fails here with a clear name.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class PreviewBehaviourRegressionTest {

    private static boolean classExists(String name) {
        try {
            Class.forName(name, false, ClassLoader.getPlatformClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    private static boolean hasMethod(Class<?> type, String name) {
        return Arrays.stream(type.getMethods()).map(Method::getName).anyMatch(name::equals);
    }

    @Test
    void pemRecordWasRenamedToPem() {
        assertFalse(classExists("java.security.PEMRecord"));
        assertTrue(classExists("java.security.PEM"));
    }

    @Test
    void stableValueWasReplacedByLazyConstant() {
        assertFalse(classExists("java.lang.StableValue"));
        assertTrue(classExists("java.lang.LazyConstant"));
    }

    @Test
    void lazyConstantHasNoSetters() {
        assertFalse(hasMethod(LazyConstant.class, "trySet"));
        assertFalse(hasMethod(LazyConstant.class, "setOrThrow"));
        assertFalse(hasMethod(LazyConstant.class, "orElseSet"));
    }

    @Test
    void anySuccessfulResultOrThrowWasRenamed() {
        assertFalse(hasMethod(Joiner.class, "anySuccessfulResultOrThrow"));
        assertTrue(hasMethod(Joiner.class, "anySuccessfulOrThrow"));
    }

    @Test
    void joinerHasAnOnTimeoutHook() {
        assertTrue(hasMethod(Joiner.class, "onTimeout"));
    }

    @Test
    void allSuccessfulOrThrowJoinReturnsAList() throws Exception {
        try (var scope = StructuredTaskScope.open(Joiner.<Integer>allSuccessfulOrThrow())) {
            scope.fork(() -> 1);
            scope.fork(() -> 2);
            Object result = scope.join();
            assertEquals(List.of(1, 2), result);
        }
    }

    @Test
    void anySuccessfulOrThrowWithNoSubtasksFailsWithNoSuchElementCause() {
        // result() throws NoSuchElementException; join() wraps whatever result() throws.
        StructuredTaskScope.FailedException e = assertThrows(StructuredTaskScope.FailedException.class, () -> {
            try (var scope = StructuredTaskScope.open(Joiner.<String>anySuccessfulOrThrow())) {
                scope.join();
            }
        });
        assertTrue(e.getCause() instanceof java.util.NoSuchElementException, String.valueOf(e.getCause()));
    }

    @Test
    void lazyListFactoryLivesOnList() throws Exception {
        assertTrue(List.class.getMethod("ofLazy", int.class, java.util.function.IntFunction.class) != null);
    }
}
