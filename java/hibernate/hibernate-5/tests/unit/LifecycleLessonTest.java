package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.hibernate5.lifecycle.LifecycleLesson;
import com.tutorials.hibernate5.support.Library;
import com.tutorials.hibernate5.support.SampleData;
import java.util.List;
import org.hibernate.FlushMode;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for lesson 5: states, dirty checking, flush modes, identity.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class LifecycleLessonTest {

    /** The walkthrough ends with the author gone. */
    @Test
    void walksThroughEveryState() {
        try (Library library = Library.open("unit_lifecycle_states")) {
            List<String> steps = LifecycleLesson.states(library);
            assertTrue(steps.get(0).contains("contains=false, id=null"), steps.get(0));
            assertTrue(steps.get(2).contains("still has 'Ursula K. Le Guin'"), steps.get(2));
            assertTrue(steps.get(3).contains("now has 'U. K. Le Guin'"), steps.get(3));
            assertEquals("after commit: find -> null", steps.get(5));
        }
    }

    /** A changed managed entity is written without an update call; queries flush first in AUTO. */
    @Test
    void dirtyCheckingAndFlushModes() {
        try (Library library = Library.open("unit_lifecycle_flush")) {
            SampleData.seed(library);
            assertEquals(1, LifecycleLesson.dirtyChecking(library));
            assertEquals(1, LifecycleLesson.queryAfterChange(library, FlushMode.AUTO));
            assertEquals(0, LifecycleLesson.queryAfterChange(library, FlushMode.COMMIT));
            assertTrue(LifecycleLesson.firstLevelCache(library).startsWith("same session: same instance=true, 1 SELECT"));
        }
    }

    /** Error path: persist refuses a detached entity. */
    @Test
    void persistRejectsDetached() {
        try (Library library = Library.open("unit_lifecycle_detached")) {
            SampleData.seed(library);
            assertEquals("javax.persistence.PersistenceException <- PersistentObjectException",
                    LifecycleLesson.persistDetached(library));
        }
    }
}
