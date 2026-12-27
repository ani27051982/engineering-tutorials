package regression.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java24.preview.primitivepatterns.PrimitivePatternsExample;
import com.tutorials.java24.preview.scopedvalues.ScopedValuesExample;
import java.util.concurrent.StructuredTaskScope;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Regression suite for the Java 24 shape of the preview APIs. Previews change from release to
 * release; these named tests document exactly what Java 24 offers, so the differences to Java 25
 * are visible (each test name says what it pins).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class PreviewBehaviourRegressionTest {

    @Test
    void shutdownOnFailureAndShutdownOnSuccessStillExistInJava24() {
        // Removed in Java 25 (JEP 505) in favour of StructuredTaskScope.open(Joiner).
        assertEquals("java.util.concurrent.StructuredTaskScope$ShutdownOnFailure",
                StructuredTaskScope.ShutdownOnFailure.class.getName());
        assertEquals(StructuredTaskScope.class, StructuredTaskScope.ShutdownOnSuccess.class.getSuperclass());
    }

    @Test
    void structuredTaskScopeHasAPublicConstructorInJava24() throws Exception {
        // Java 24 scopes are created with `new`; Java 25 scopes only via static open(...) factories.
        assertEquals(0, StructuredTaskScope.class.getConstructor().getParameterCount());
    }

    @Test
    void ioClassLivesInJavaIoInJava24() throws Exception {
        // Simple source files statically import java.io.IO in Java 24; Java 25 moved IO to java.lang.
        assertEquals("java.io.IO", Class.forName("java.io.IO").getName());
        assertThrows(ClassNotFoundException.class, () -> Class.forName("java.lang.IO"));
    }

    @Test
    void scopedValueOrElseAcceptsNullInJava24() {
        assertNull(ScopedValuesExample.CURRENT_USER.orElse(null));
    }

    @Test
    void scopedValueHasNoStaticRunWhereSinceJava24() {
        // JEP 487 removed callWhere/runWhere; only ScopedValue.where(...).run/call remain.
        assertThrows(NoSuchMethodException.class,
                () -> ScopedValue.class.getMethod("runWhere", ScopedValue.class, Object.class, Runnable.class));
        assertThrows(NoSuchMethodException.class, () -> ScopedValue.class.getMethod("callWhere",
                ScopedValue.class, Object.class, ScopedValue.CallableOp.class));
    }

    @Test
    void negativeZeroIsNotAnExactInt() {
        assertEquals("not an int", PrimitivePatternsExample.asInt(-0.0));
    }

    @Test
    void kdfInstancesAreCreatedByAlgorithmName() throws Exception {
        assertEquals("HKDF-SHA256", javax.crypto.KDF.getInstance("HKDF-SHA256").getAlgorithm());
    }
}
