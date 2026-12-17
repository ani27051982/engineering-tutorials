package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java15.hiddenclasses.HiddenClassesExample;
import java.lang.invoke.MethodHandles;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link HiddenClassesExample}: a hidden class is hidden, unnamed for
 * {@code Class.forName}, unique per definition, and only definable in the lookup's own package.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class HiddenClassesExampleTest {

    @Test
    void definedClassIsHiddenAndNotFindableByName() throws Exception {
        Class<?> hidden = HiddenClassesExample.defineHidden(HiddenClassesExample.templateBytes());
        assertTrue(hidden.isHidden());
        assertTrue(hidden.getName().contains("/"), hidden.getName());
        assertFalse(HiddenClassesExample.findableByName(hidden.getName()));
    }

    @Test
    void eachDefinitionIsANewClass() throws Exception {
        byte[] bytes = HiddenClassesExample.templateBytes();
        assertNotSame(HiddenClassesExample.defineHidden(bytes), HiddenClassesExample.defineHidden(bytes));
    }

    @Test
    void hiddenInstanceWorksThroughItsInterface() {
        assertEquals("hello from a class with isHidden()=true", HiddenClassesExample.greetFromHiddenClass());
    }

    @Test
    void ordinaryClassesAreNotHidden() {
        assertFalse(String.class.isHidden());
        assertTrue(HiddenClassesExample.findableByName("java.lang.String"));
    }

    /** The bytes must describe a class in the SAME package as the lookup class. */
    @Test
    void lookupFromAnotherPackageIsRejected() {
        // This test class is in package "unit", the template is in ...hiddenclasses.
        assertThrows(IllegalArgumentException.class,
                () -> MethodHandles.lookup().defineHiddenClass(HiddenClassesExample.templateBytes(), true));
    }

    @Test
    void garbageBytesAreRejected() {
        assertThrows(ClassFormatError.class,
                () -> HiddenClassesExample.defineHidden(new byte[]{1, 2, 3, 4}));
    }
}
