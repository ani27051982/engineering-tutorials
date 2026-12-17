package unit.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java24.preview.scopedvalues.ScopedValuesExample;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ScopedValuesExample} (JEP 487, PREVIEW in Java 24, fourth preview):
 * binding, rebinding,
 * unbound access and the fact that a binding ends with its call, even on an exception.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ScopedValuesTest {

    @Test
    void bindingIsVisibleInsideTheCall() {
        assertEquals("user=alice", ScopedValuesExample.handle("alice"));
    }

    @Test
    void twoValuesBoundWithOneCarrier() {
        assertEquals("user=bob request=7", ScopedValuesExample.handle("bob", 7));
    }

    @Test
    void noBindingOutsideTheCall() {
        ScopedValuesExample.handle("alice");
        assertFalse(ScopedValuesExample.CURRENT_USER.isBound());
        assertEquals("user=anonymous", ScopedValuesExample.auditLine());
    }

    @Test
    void innerBindingShadowsOnlyForItsOwnCall() {
        assertEquals(List.of("alice", "admin", "alice"), ScopedValuesExample.nestedRebinding());
    }

    @Test
    void getOnUnboundValueThrows() {
        assertEquals("NoSuchElementException", ScopedValuesExample.readUnbound());
    }

    @Test
    void bindingEndsEvenWhenTheCallThrows() {
        assertThrows(IllegalStateException.class, () -> ScopedValue.where(ScopedValuesExample.CURRENT_USER, "eve").run(() -> {
            throw new IllegalStateException("boom");
        }));
        assertFalse(ScopedValuesExample.CURRENT_USER.isBound());
    }

    @Test
    void plainThreadsDoNotInheritBindings() throws InterruptedException {
        assertEquals("<unbound>", ScopedValuesExample.plainThreadSees());
    }

    @Test
    void nullKeyIsRejected() {
        assertThrows(NullPointerException.class, () -> ScopedValue.where(null, "x"));
    }

    @Test
    void orElseAcceptsNullInJava24() {
        // Java 24 still allows a null fallback; Java 25 (JEP 506) rejects it with an NPE.
        assertEquals(null, ScopedValuesExample.CURRENT_USER.orElse(null));
    }
}
