package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.tutorials.java22.preview.scopedvalues.ScopedValuesExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ScopedValuesExample} (second PREVIEW in Java 22, JEP 464): binding, rebinding,
 * automatic unbinding and inheritance by structured subtasks.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ScopedValuesPreviewTest {

    /** The value is visible inside the binding and unbound again afterwards. */
    @Test
    void valueVisibleOnlyInsideBinding() {
        assertEquals("hello dave", ScopedValuesExample.handleRequest("dave"));
        assertFalse(ScopedValuesExample.USER.isBound());
        assertEquals("hello anonymous", ScopedValuesExample.greetCurrentUser());
    }

    /** A nested binding shadows the outer one only for the nested call. */
    @Test
    void nestedBindingShadowsAndRestores() throws Exception {
        assertEquals("outer=alice inner=admin back=alice", ScopedValuesExample.rebind());
    }

    /** Error path: get() on an unbound value throws NoSuchElementException. */
    @Test
    void unboundGetThrows() {
        assertEquals("isBound=false get() -> NoSuchElementException", ScopedValuesExample.readUnbound());
    }

    /** Subtasks forked in a StructuredTaskScope see the parent's binding. */
    @Test
    void forkedSubtasksInheritBinding() throws Exception {
        assertEquals("child A sees erin, child B sees erin", ScopedValuesExample.inheritedByForkedSubtasks("erin"));
    }

    /** Plain threads started with new Thread() do NOT inherit scoped values. */
    @Test
    void plainThreadsDoNotInherit() throws Exception {
        boolean[] boundInChild = new boolean[1];
        ScopedValue.where(ScopedValuesExample.USER, "x").call(() -> {
            Thread t = Thread.ofPlatform().start(() -> boundInChild[0] = ScopedValuesExample.USER.isBound());
            t.join();
            return null;
        });
        assertFalse(boundInChild[0]);
    }
}
