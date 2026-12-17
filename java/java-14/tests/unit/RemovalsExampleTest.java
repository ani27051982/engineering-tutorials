package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java14.removals.RemovalsExample;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the removal checks.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class RemovalsExampleTest {

    /** Pack200 API, module and tools are gone. */
    @Test
    void pack200IsGone() {
        assertTrue(RemovalsExample.pack200ApiRemoved());
        assertFalse(RemovalsExample.systemModulePresent("jdk.pack"));
        assertFalse(RemovalsExample.toolPresent("pack200"));
        assertFalse(RemovalsExample.toolPresent("unpack200"));
    }

    /** Sanity check of the helpers on things that do exist. */
    @Test
    void presentThingsAreFound() {
        assertTrue(RemovalsExample.systemModulePresent("java.base"));
        assertTrue(RemovalsExample.toolPresent("java"));
    }

    /** The CMS launch arguments. */
    @Test
    void cmsArgs() {
        assertEquals(List.of("-XX:+UseConcMarkSweepGC", "-version"), RemovalsExample.cmsLaunchArgs());
    }
}
