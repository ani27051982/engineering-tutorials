package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java20.changedbehaviour.ChangedBehaviour;
import java.util.IdentityHashMap;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ChangedBehaviour}: IdentityHashMap's value comparisons by identity and
 * Thread.stop() refusing to work, both Java 20 behaviour changes.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ChangedBehaviourTest {

    @Test
    void removeWithEqualButDifferentValueRemovesNothing() {
        assertFalse(ChangedBehaviour.removeWithEqualValue());
    }

    @Test
    void removeWithTheSameValueObjectStillWorks() {
        assertTrue(ChangedBehaviour.removeWithSameValue());
    }

    @Test
    void replaceWithEqualButDifferentValueReplacesNothing() {
        assertEquals("v", ChangedBehaviour.replaceWithEqualValue());
    }

    @Test
    void replaceWithTheSameValueObjectWorks() {
        Map<String, String> map = new IdentityHashMap<>();
        String key = "k";
        String value = new String("v");
        map.put(key, value);
        assertTrue(map.replace(key, value, "new"));
        assertEquals("new", map.get(key));
    }

    @Test
    void threadStopIsUnsupported() throws Exception {
        assertEquals("UnsupportedOperationException", ChangedBehaviour.stopThread());
    }
}
