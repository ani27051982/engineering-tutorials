package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java8.methodreferences.MethodReferencesExample;
import java.util.Arrays;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link MethodReferencesExample}: all four kinds of method reference plus
 * array constructor references.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class MethodReferencesTest {

    @Test
    void staticReferenceParsesAndPropagatesErrors() {
        assertEquals(Arrays.asList(1, 22), MethodReferencesExample.parseAll(Arrays.asList("1", "22")));
        // Integer::parseInt still throws for bad input: the reference adds no error handling.
        assertThrows(NumberFormatException.class, () -> MethodReferencesExample.parseAll(Arrays.asList("x")));
    }

    @Test
    void boundAndUnboundReferences() {
        assertEquals(Arrays.asList("pre-a"), MethodReferencesExample.prefixAll("pre-", Arrays.asList("a")));
        assertEquals(Arrays.asList("AB"), MethodReferencesExample.upperAll(Arrays.asList("ab")));
        assertEquals(0, MethodReferencesExample.compareIgnoringCase("JAVA", "java"));
        assertTrue(MethodReferencesExample.compareIgnoringCase("a", "B") < 0);
    }

    @Test
    void constructorReferencesCreateObjectsAndArrays() {
        assertEquals("set=[a, b, c], point=(3,4), array length=3", MethodReferencesExample.constructorReferences());
        assertArrayEquals(new String[] {"x", "y"}, MethodReferencesExample.toTypedArray(Arrays.asList("x", "y")));
        assertEquals(0, MethodReferencesExample.toTypedArray(Arrays.<String>asList()).length);
    }

    @Test
    void referencesToFunctionObjectAndCollectionMethods() {
        assertEquals(Arrays.asList(3, 5), MethodReferencesExample.lengthsVia(Arrays.asList("one", "three")));
    }
}
