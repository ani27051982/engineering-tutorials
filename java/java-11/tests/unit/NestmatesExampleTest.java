package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java11.nestmates.NestmatesExample;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link NestmatesExample}: nest host, members, nestmate checks and the private
 * reflective access that nests allow (and that strangers still do not get).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class NestmatesExampleTest {

    /** Every nested type reports the top-level class as its host. */
    @Test
    void nestHost() {
        assertSame(NestmatesExample.class, NestmatesExample.host(NestmatesExample.Inner.class));
        assertSame(NestmatesExample.class, NestmatesExample.host(NestmatesExample.Listener.class));
        assertSame(String.class, NestmatesExample.host(String.class), "a top-level class hosts itself");
    }

    /** The member list contains the host and both nested types. */
    @Test
    void nestMembers() {
        assertEquals(List.of("Inner", "Listener", "NestmatesExample"), NestmatesExample.members(NestmatesExample.class));
        assertEquals(NestmatesExample.class, NestmatesExample.class.getNestMembers()[0], "host comes first");
    }

    /** isNestmateOf is symmetric inside the nest and false outside. */
    @Test
    void nestmateChecks() {
        assertTrue(NestmatesExample.nestmates(NestmatesExample.Inner.class, NestmatesExample.class));
        assertTrue(NestmatesExample.nestmates(NestmatesExample.class, NestmatesExample.Inner.class));
        assertFalse(NestmatesExample.nestmates(NestmatesExample.Inner.class, Object.class));
    }

    /** A nestmate may reflectively call private members without setAccessible. */
    @Test
    void nestmateReflectionWorks() throws Exception {
        assertEquals("secret #42", NestmatesExample.Inner.callHostPrivately());
        assertEquals(41, NestmatesExample.Inner.readHostCounter());
    }

    /** A class outside the nest (this test) is still refused. */
    @Test
    void outsiderReflectionIsRefused() throws Exception {
        // The private constructor is a private member like secret(); this test class is not a
        // nestmate, so the access check refuses it (before any instance would be needed).
        assertThrows(IllegalAccessException.class, () -> NestmatesExample.class.getDeclaredConstructor().newInstance());
    }

    /** No access$ bridge methods are generated any more. */
    @Test
    void noSyntheticBridges() {
        assertEquals(List.of(), NestmatesExample.syntheticAccessors(NestmatesExample.class));
    }
}
