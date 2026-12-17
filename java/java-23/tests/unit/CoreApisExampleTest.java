package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java23.coreapis.CoreApisExample;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link CoreApisExample}: the smaller Java 23 library changes.
 *
 * <p>Each test exercises one API with a normal case and, where the API has one, an edge or
 * error case (negative durations, unknown algorithms, malformed numbers).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CoreApisExampleTest {

    private static final Instant START = Instant.parse("2024-09-17T10:00:00Z");

    /** Instant.until(Instant) returns the exact Duration between the two instants. */
    @Test
    void untilReturnsDuration() {
        assertEquals(Duration.ofSeconds(5405), CoreApisExample.elapsed(START, Instant.parse("2024-09-17T11:30:05Z")));
    }

    /** Edge cases: the same instant gives zero, an earlier end gives a negative duration. */
    @Test
    void untilIsZeroOrNegative() {
        assertEquals(Duration.ZERO, CoreApisExample.elapsed(START, START));
        assertTrue(CoreApisExample.elapsed(START, START.minusSeconds(1)).isNegative());
    }

    /** All random algorithms are in java.base now; unknown names are reported as unavailable. */
    @Test
    void algorithmsComeFromJavaBase() {
        assertEquals(List.of("L64X128MixRandom=true", "Xoshiro256PlusPlus=true", "Nope=false"),
                CoreApisExample.algorithmsAvailable(List.of("L64X128MixRandom", "Xoshiro256PlusPlus", "Nope")));
        assertTrue(CoreApisExample.jdkRandomModuleRemoved());
    }

    /** The same seed gives the same draw: reproducibility for seedable algorithms. */
    @Test
    void seededDrawIsReproducible() {
        int first = CoreApisExample.seededDraw("Xoshiro256PlusPlus", 7);
        assertEquals(first, CoreApisExample.seededDraw("Xoshiro256PlusPlus", 7));
        assertTrue(first >= 0 && first < 1000);
    }

    /** Seeding an algorithm that cannot be seeded now fails loudly instead of ignoring the seed. */
    @Test
    void seedingSecureRandomThrows() {
        assertEquals("UnsupportedOperationException", CoreApisExample.trySeeding("SecureRandom"));
        assertEquals("seeded", CoreApisExample.trySeeding("L64X128MixRandom"));
    }

    /** A well-formed number parses the same way in both modes. */
    @Test
    void wellFormedNumberParsesInBothModes() {
        assertEquals("1234", CoreApisExample.parseInteger("1,234", false));
        assertEquals("1234", CoreApisExample.parseInteger("1,234", true));
    }

    /** Lenient parsing stops at garbage and returns the prefix; strict parsing rejects the input. */
    @Test
    void strictParsingRejectsTrailingGarbage() {
        assertEquals("1234", CoreApisExample.parseInteger("1,234abc", false));
        assertEquals("ParseException at index 5", CoreApisExample.parseInteger("1,234abc", true));
    }

    /** Strict parsing also checks where grouping separators sit. */
    @Test
    void strictParsingRejectsMisplacedGrouping() {
        assertEquals("1234", CoreApisExample.parseInteger("12,34", false));
        assertTrue(CoreApisExample.parseInteger("12,34", true).startsWith("ParseException"));
    }

    /** Error path of the factory itself: an unknown algorithm name is an IllegalArgumentException. */
    @Test
    void unknownAlgorithmIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> CoreApisExample.seededDraw("NoSuchAlgo", 1));
    }
}
