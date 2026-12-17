package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java8.optional.OptionalExample;
import java.util.NoSuchElementException;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link OptionalExample}: lookups, flatMap/filter chains, laziness of
 * orElseGet, and the error paths of of(null), get() and orElseThrow.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class OptionalTest {

    @Test
    void findUserReturnsEmptyInsteadOfNull() {
        assertTrue(OptionalExample.findUser(1).isPresent());
        assertFalse(OptionalExample.findUser(99).isPresent());
    }

    @Test
    void flatMapHandlesNestedOptional() {
        assertEquals("COUNTESS", OptionalExample.nicknameOf(1));
        assertEquals("(no nickname)", OptionalExample.nicknameOf(2));
        assertEquals("(no user)", OptionalExample.nicknameOf(3));
    }

    @Test
    void filterChainValidatesPort() {
        assertEquals(9090, OptionalExample.portOrDefault("9090"));
        assertEquals(8080, OptionalExample.portOrDefault(null));
        assertEquals(8080, OptionalExample.portOrDefault("0"));      // below range
        assertEquals(8080, OptionalExample.portOrDefault("70000"));  // above range
        assertEquals(8080, OptionalExample.portOrDefault("80a"));    // not a number
        assertEquals(65535, OptionalExample.portOrDefault("65535")); // boundary
    }

    @Test
    void orElseIsEagerOrElseGetIsLazy() {
        assertEquals("orElse computed default 1x, orElseGet 0x", OptionalExample.orElseVersusOrElseGet());
    }

    @Test
    void orElseThrowAndIfPresent() {
        assertEquals("Ada", OptionalExample.requireUserName(1));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> OptionalExample.requireUserName(7));
        assertEquals("no user with id 7", e.getMessage());
        assertEquals("Hello, Ada", OptionalExample.greetIfPresent(1));
        assertEquals("", OptionalExample.greetIfPresent(7));
    }

    @Test
    void misuseFailsFast() {
        assertThrows(NullPointerException.class, () -> Optional.of(null));
        assertThrows(NoSuchElementException.class, () -> Optional.empty().get());
    }

    @Test
    void primitiveOptionalFromStream() {
        assertEquals(9, OptionalExample.max(3, 9, 4).getAsInt());
        assertFalse(OptionalExample.max().isPresent());
    }
}
