package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.stream.Gatherers;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Regression suite, part 2b: behaviour pins for the Java 22 PREVIEW APIs. Previews change between
 * releases, so these tests document exactly what Java 22 does.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class PreviewBehaviourRegressionTest {

    /** windowSliding emits one (short) window when the input is smaller than the window. */
    @Test
    void windowSlidingOnShortInputEmitsOneWindow() {
        assertEquals(List.of(List.of(1)), Stream.of(1).gather(Gatherers.windowSliding(3)).toList());
    }

    /** windowSliding emits nothing for an empty stream. */
    @Test
    void windowSlidingOnEmptyInputEmitsNothing() {
        assertEquals(List.of(), Stream.<Integer>empty().gather(Gatherers.windowSliding(3)).toList());
    }

    /** The windows are unmodifiable lists. */
    @Test
    void windowsAreUnmodifiable() {
        List<Integer> window = Stream.of(1, 2).gather(Gatherers.windowFixed(2)).findFirst().orElseThrow();
        assertThrows(UnsupportedOperationException.class, () -> window.add(3));
    }

    /** In Java 22 ScopedValue.Carrier.call takes a Callable and declares Exception (changed in 23). */
    @Test
    void carrierCallTakesCallableInJava22() throws Exception {
        assertEquals(List.of(java.util.concurrent.Callable.class),
                List.of(ScopedValue.Carrier.class.getMethod("call", java.util.concurrent.Callable.class).getParameterTypes()));
    }

    /** STR is still available in Java 22 (it was withdrawn in 23). */
    @Test
    void stringTemplatesStillExistInJava22() {
        String who = "22";
        assertEquals("Java 22", STR."Java \{who}");
    }
}
