package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java10.optional.OptionalOrElseThrowExample;
import com.tutorials.java10.versioning.TimeBasedVersionExample;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@code Optional.orElseThrow()} (and its primitive twins) and for the
 * time-based version accessors of {@link Runtime.Version} (JEP 322).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class OptionalAndVersionTest {

    @Test
    void orElseThrowReturnsThePresentValue() {
        assertEquals("ada", OptionalOrElseThrowExample.mustFind(1));
        assertEquals(9, OptionalOrElseThrowExample.max(List.of(3, 9, 4)));
    }

    @Test
    void orElseThrowOnEmptyThrowsNoSuchElement() {
        assertThrows(NoSuchElementException.class, () -> OptionalOrElseThrowExample.mustFind(42));
        assertThrows(NoSuchElementException.class, () -> OptionalOrElseThrowExample.max(List.of()));
        assertThrows(NoSuchElementException.class, () -> OptionalLong.empty().orElseThrow());
        assertThrows(NoSuchElementException.class, () -> OptionalDouble.empty().orElseThrow());
        assertEquals("id 9 -> NoSuchElementException: No value present", OptionalOrElseThrowExample.describe(9));
    }

    @Test
    void orElseThrowBehavesLikeGet() {
        Optional<String> some = OptionalOrElseThrowExample.find(2);
        assertEquals(some.get(), some.orElseThrow());
    }

    @Test
    void versionAccessorsUseTheNewNames() {
        assertEquals("10.0.2+13 -> feature=10 interim=0 update=2 patch=0 build=13",
                TimeBasedVersionExample.describe("10.0.2+13"));
        assertEquals("10 -> feature=10 interim=0 update=0 patch=0 build=-", TimeBasedVersionExample.describe("10"));
    }

    @Test
    void deprecatedNamesReturnTheSameNumbers() {
        assertEquals("major=10/feature=10, minor=0/interim=0, security=2/update=2",
                TimeBasedVersionExample.oldNamesSameNumbers("10.0.2"));
    }

    @Test
    void versionGateComparesNumbersNotStrings() {
        assertEquals(List.of("10", "11", "21"), TimeBasedVersionExample.atLeast(List.of("9.0.4", "10", "11", "21"), 10));
        assertThrows(IllegalArgumentException.class, () -> TimeBasedVersionExample.describe("1.8.0_181"));
    }

    @Test
    void runtimeHasVersionDate() {
        assertTrue(TimeBasedVersionExample.versionDateLooksLikeIsoDate());
        assertTrue(Runtime.version().feature() >= 10);
    }
}
