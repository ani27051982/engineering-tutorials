package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java8.functionalinterfaces.FunctionalInterfacesExample;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link FunctionalInterfacesExample}: composition order, predicate algebra,
 * lazy suppliers, primitive specialisations and a custom functional interface.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class FunctionalInterfacesTest {

    @Test
    void andThenAndComposeApplyInOppositeOrder() {
        // (5 + 1) * 2 = 12 versus 5 * 2 + 1 = 11
        assertEquals("andThen=12, compose=11", FunctionalInterfacesExample.andThenVersusCompose(5));
    }

    @Test
    void composedPredicateFollowsAndOrNegate() {
        Predicate<String> p = FunctionalInterfacesExample.javaishName();
        assertTrue(p.test("Java"));
        assertTrue(p.test("Scala"));   // ends with a
        assertFalse(p.test("Jakarta")); // excluded by negate
        assertFalse(p.test(""));        // empty rejected first
        assertFalse(p.test("Kotlin"));
        assertEquals(Arrays.asList("Java", "Jython"),
                FunctionalInterfacesExample.filterJavaish(Arrays.asList("Java", "Go", "Jython")));
    }

    @Test
    void consumersRunInChainOrder() {
        assertEquals(Arrays.asList("audit:x", "store:x"), FunctionalInterfacesExample.chainedConsumers("x"));
    }

    @Test
    void supplierOnlyRunsWhenNeeded() {
        AtomicInteger calls = new AtomicInteger();
        assertEquals("set", FunctionalInterfacesExample.valueOrCompute("set", () -> "c" + calls.incrementAndGet()));
        assertEquals(0, calls.get()); // fallback never invoked
        assertEquals("c1", FunctionalInterfacesExample.valueOrCompute(null, () -> "c" + calls.incrementAndGet()));
    }

    @Test
    void primitiveSpecialisationsAndToIntFunction() {
        assertEquals(30, FunctionalInterfacesExample.sumOfEvens(new int[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10}));
        assertEquals(0, FunctionalInterfacesExample.sumOfEvens(new int[0]));
        assertEquals(6, FunctionalInterfacesExample.total(Arrays.asList("a", "bb", "ccc"), String::length));
    }

    @Test
    void biFunctionUnaryOperatorAndMinBy() {
        assertEquals("repeat=ababab, upper=JAVA, shorter=fn, identity=same",
                FunctionalInterfacesExample.biAndOperatorVariants());
    }

    @Test
    void customFunctionalInterfaceChainsWithDefaultMethod() {
        // 10000 - 10% = 9000, + 250 shipping = 9250
        assertEquals(9250, FunctionalInterfacesExample.discountThenShipping(10_000));
        assertEquals(250, FunctionalInterfacesExample.discountThenShipping(0));
        FunctionalInterfacesExample.PriceRule doubleIt = c -> c * 2;
        assertEquals(12, doubleIt.then(c -> c + 2).apply(5));
    }
}
