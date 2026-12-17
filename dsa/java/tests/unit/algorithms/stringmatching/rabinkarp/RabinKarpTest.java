package unit.algorithms.stringmatching.rabinkarp;

import algorithms.stringmatching.rabinkarp.RabinKarp;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link RabinKarp}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class RabinKarpTest {

    @Test
    void hash() {
        assertEquals(0, RabinKarp.rabinKarpHash(""));
        assertEquals(97, RabinKarp.rabinKarpHash("a"));
        assertEquals(97 * 256 + 98, RabinKarp.rabinKarpHash("ab"));
        assertEquals(6382179, RabinKarp.rabinKarpHash("abc"));
    }

    @Test
    void hashStaysInRange() {
        long h = RabinKarp.rabinKarpHash("~".repeat(1000));
        assertEquals(true, h >= 0 && h < RabinKarp.MOD);
    }

    @Test
    void search() {
        assertEquals(List.of(0, 1, 2, 3), RabinKarp.rabinKarpSearch("aaaaa", "aa"));
        assertEquals(List.of(0, 7), RabinKarp.rabinKarpSearch("abracadabra", "abra"));
        assertEquals(List.of(), RabinKarp.rabinKarpSearch("ab", "abc"));
        assertEquals(List.of(0), RabinKarp.rabinKarpSearch("same", "same"));
    }

    @Test
    @DisplayName("windows with the pattern's hash but different text are not reported")
    void collisionsAreVerified() {
        assertEquals(RabinKarp.rabinKarpHash("cavsow"), RabinKarp.rabinKarpHash("wxuuev"));
        assertEquals(List.of(6), RabinKarp.rabinKarpSearch("cavsowwxuuevcavsow", "wxuuev"));
    }

    @Test
    void rejectsEmptyPattern() {
        assertThrows(IllegalArgumentException.class, () -> RabinKarp.rabinKarpSearch("abc", ""));
    }
}
