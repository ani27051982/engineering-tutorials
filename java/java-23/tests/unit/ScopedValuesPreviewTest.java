package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java23.preview.scopedvalues.ScopedValuesExample;
import java.io.IOException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ScopedValuesExample} (JEP 481, third PREVIEW in Java 23): binding,
 * rebinding, automatic unbinding, inheritance by forked subtasks, and the new exception
 * transparency of {@code CallableOp}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ScopedValuesPreviewTest {

    /** Two values bound in one chain are both visible inside the call. */
    @Test
    void chainedWhereBindsBoth() {
        assertEquals("hello eve [r-1]", ScopedValuesExample.handleRequest("eve", "r-1"));
    }

    /** Outside a binding the fallback is used, and the binding does not leak after the call. */
    @Test
    void bindingEndsWithTheCall() {
        ScopedValuesExample.handleRequest("eve", "r-2");
        assertFalse(ScopedValuesExample.USER.isBound());
        assertEquals("hello anonymous", ScopedValuesExample.greetCurrentUser());
    }

    /** A nested binding shadows the outer one only for the nested call. */
    @Test
    void rebindingIsScoped() {
        assertEquals("outer=alice inner=admin back=alice", ScopedValuesExample.rebind());
    }

    /** The checked exception keeps its exact type through call(): IOException, not Exception. */
    @Test
    void checkedExceptionPassesThroughWithItsType() throws IOException {
        assertEquals("config of frank", ScopedValuesExample.configFor("frank"));
        IOException e = assertThrows(IOException.class, () -> ScopedValuesExample.configFor("nobody"));
        assertEquals("no config for nobody", e.getMessage());
    }

    /** Subtasks forked inside the binding see the parent's value. */
    @Test
    void forkedSubtasksInheritBinding() throws Exception {
        assertEquals("child A sees gina, child B sees gina", ScopedValuesExample.inheritedByForkedSubtasks("gina"));
    }

    /** Error path: get() on an unbound value throws NoSuchElementException. */
    @Test
    void unboundGetThrows() {
        assertEquals("isBound=false get() -> NoSuchElementException", ScopedValuesExample.readUnbound());
    }
}
