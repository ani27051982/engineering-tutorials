package regression.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.security.PEMRecord;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.Joiner;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Named regressions for Java 25's preview APIs. They pin exactly the details that the Java 26
 * previews change (and so document the migration): the Joiner names and result types, the
 * PEMRecord name, and StableValue's set-once rule.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class PreviewBehaviourRegressionTest {

    @Test
    void allSuccessfulOrThrowReturnsAStreamOfSubtasksInJava25() throws Exception {
        try (var scope = StructuredTaskScope.open(Joiner.<String>allSuccessfulOrThrow())) {
            scope.fork(() -> "a");
            Object result = scope.join();
            assertTrue(result instanceof java.util.stream.Stream<?>, "Java 26 returns a List instead");
        }
    }

    @Test
    void anySuccessfulJoinerIsNamedAnySuccessfulResultOrThrowInJava25() throws Exception {
        // Renamed to anySuccessfulOrThrow in Java 26 (JEP 525).
        assertEquals("anySuccessfulResultOrThrow", Joiner.class.getMethod("anySuccessfulResultOrThrow").getName());
        assertThrows(NoSuchMethodException.class, () -> Joiner.class.getMethod("anySuccessfulOrThrow"));
    }

    @Test
    void joinOnADefaultScopeReturnsNullOnSuccess() throws Exception {
        try (var scope = StructuredTaskScope.open()) {
            scope.fork(() -> 1);
            assertEquals(null, scope.join());
        }
    }

    @Test
    void pemRecordIsTheJava25NameForUnknownPemTypes() {
        // Renamed to java.security.PEM in Java 26 (JEP 524).
        assertEquals("java.security.PEMRecord", PEMRecord.class.getName());
    }

    @Test
    void stableValueCannotBeSetTwice() {
        StableValue<Integer> value = StableValue.of();
        value.setOrThrow(1);
        assertThrows(IllegalStateException.class, () -> value.setOrThrow(2));
        assertEquals(1, value.orElseThrow());
    }

    @Test
    void stableValueAcceptsNullContentInJava25() {
        StableValue<String> value = StableValue.of();
        // null is a legal content for StableValue in Java 25 (LazyConstant in 26 forbids it).
        assertEquals(null, value.orElseSet(() -> null));
        assertTrue(value.isSet());
    }

    @Test
    void negativeZeroIsNotAnExactInt() {
        double negativeZero = -0.0;
        assertTrue(!(negativeZero instanceof int));
    }
}
