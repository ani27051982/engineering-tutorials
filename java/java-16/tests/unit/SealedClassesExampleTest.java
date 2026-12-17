package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java16.sealedclasses.SealedClassesExample;
import com.tutorials.java16.sealedclasses.SealedClassesExample.Failure;
import com.tutorials.java16.sealedclasses.SealedClassesExample.Ok;
import com.tutorials.java16.sealedclasses.SealedClassesExample.ParseResult;
import com.tutorials.java16.sealedclasses.SealedClassesExample.TowTruck;
import com.tutorials.java16.sealedclasses.SealedClassesExample.Truck;
import com.tutorials.java16.sealedclasses.SealedClassesExample.Vehicle;
import com.tutorials.java16.sealedclasses.SealedClassesExample.Warning;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link SealedClassesExample} (PREVIEW in Java 16): records as permitted
 * subclasses, rendering every alternative, and the Java 16 reflection API.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SealedClassesExampleTest {

    @Test
    void parseProducesEachAlternative() {
        assertEquals(new Ok(1), SealedClassesExample.parse("1"));
        assertEquals(new Warning(2, "stripped spaces"), SealedClassesExample.parse(" 2"));
        assertEquals(new Failure("not a number: two"), SealedClassesExample.parse("two"));
        assertEquals(new Failure("no input"), SealedClassesExample.parse(null));
    }

    @Test
    void renderCoversEveryPermittedRecord() {
        assertEquals("ok 1", SealedClassesExample.render(new Ok(1)));
        assertEquals("ok 2 (warning: w)", SealedClassesExample.render(new Warning(2, "w")));
        assertEquals("error: e", SealedClassesExample.render(new Failure("e")));
    }

    @Test
    void getPermittedSubclassesReturnsClasses() {
        assertEquals(List.of("Ok", "Warning", "Failure"), SealedClassesExample.permitted(ParseResult.class));
        assertEquals(List.of("Car", "Truck"), SealedClassesExample.permitted(Vehicle.class));
    }

    @Test
    void nonSealedAndFinalTypesPermitNothing() {
        assertFalse(Truck.class.isSealed());
        assertEquals(List.of(), SealedClassesExample.permitted(Truck.class));
        assertEquals(List.of(), SealedClassesExample.permitted(String.class));
        assertTrue(ParseResult.class.isSealed());
    }

    @Test
    void subclassOfNonSealedBranch() {
        assertEquals(10, new TowTruck().wheels());
        assertTrue(new TowTruck() instanceof Vehicle);
    }
}
