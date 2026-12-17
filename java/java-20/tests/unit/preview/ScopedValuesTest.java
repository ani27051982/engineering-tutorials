package unit.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java20.incubator.scopedvalues.ScopedValues;
import java.util.NoSuchElementException;
import jdk.incubator.concurrent.ScopedValue;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ScopedValues} (JEP 429, incubator in Java 20): binding, reading,
 * rebinding, unbound access and inheritance. Needs JDK 20 with the enable-preview and
 * add-modules flags, so it only runs in CI.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ScopedValuesTest {

    @Test
    void bindingIsVisibleDeepInTheCall() throws Exception {
        assertEquals("alice did login (request none)", ScopedValues.handle("alice", "login"));
    }

    @Test
    void carrierBindsSeveralValues() throws Exception {
        assertEquals("bob did pay (request r-1)", ScopedValues.handleWithRequestId("bob", "r-1", "pay"));
    }

    @Test
    void unboundValueThrowsNoSuchElement() {
        assertEquals("isBound=false, get() -> NoSuchElementException", ScopedValues.readUnbound());
        // Error path, directly: the test thread has no binding.
        assertThrows(NoSuchElementException.class, ScopedValues.USER::get);
        assertEquals("fallback", ScopedValues.USER.orElse("fallback"));
    }

    @Test
    void bindingEndsWhenTheCallReturns() throws Exception {
        ScopedValues.handle("alice", "login");
        assertFalse(ScopedValues.USER.isBound());
    }

    @Test
    void innerRebindingIsUndoneAfterwards() throws Exception {
        assertEquals("alice|system|alice", ScopedValues.rebinding());
    }

    @Test
    void structuredSubtasksInheritTheBinding() throws Exception {
        assertEquals("subtask 1 sees bob, subtask 2 sees bob", ScopedValues.inheritedByStructuredSubtasks());
    }

    @Test
    void plainThreadsDoNotInherit() throws Exception {
        assertEquals("plain thread sees a binding: false", ScopedValues.notInheritedByPlainThreads());
    }

    @Test
    void nullCanBeBoundToo() throws Exception {
        // Edge case: binding null is allowed; the value is then bound to null.
        ScopedValue<String> key = ScopedValue.newInstance();
        assertTrue(ScopedValue.where(key, null, () -> key.isBound() && key.get() == null));
    }
}
