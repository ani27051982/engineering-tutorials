package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java15.helpfulnpe.HelpfulNpeExample;
import com.tutorials.java15.helpfulnpe.HelpfulNpeExample.Order;
import java.util.Objects;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link HelpfulNpeExample}: the exact JVM-generated messages (the main code is
 * compiled with debug information, so local names appear) and the cases that get no message.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class HelpfulNpeExampleTest {

    @Test
    void parameterNameAppears() {
        assertEquals("Cannot invoke \"String.length()\" because \"text\" is null",
                HelpfulNpeExample.messageOf(() -> HelpfulNpeExample.lengthOf(null)));
    }

    @Test
    void arrayAccess() {
        assertEquals("Cannot load from int array because \"values\" is null",
                HelpfulNpeExample.messageOf(() -> HelpfulNpeExample.firstOf(null)));
    }

    @Test
    void fieldChainNamesTheNullLink() {
        assertEquals("Cannot read field \"name\" because \"order.customer\" is null",
                HelpfulNpeExample.messageOf(() -> HelpfulNpeExample.customerNameLength(new Order())));
    }

    @Test
    void unboxingMentionsIntValue() {
        assertEquals("Cannot invoke \"java.lang.Integer.intValue()\" because \"boxed\" is null",
                HelpfulNpeExample.messageOf(() -> HelpfulNpeExample.unbox(null)));
    }

    @Test
    void returnValueOfAMethod() {
        assertEquals("Cannot invoke \"String.length()\" because the return value of "
                        + "\"com.tutorials.java15.helpfulnpe.HelpfulNpeExample.findNickname()\" is null",
                HelpfulNpeExample.messageOf(HelpfulNpeExample::nicknameLength));
    }

    /** Only JVM-raised NPEs get a computed message. */
    @Test
    void explicitlyCreatedNpeHasNoMessage() {
        assertNull(HelpfulNpeExample.messageOf(() -> Objects.requireNonNull(null)));
        assertEquals("custom", HelpfulNpeExample.messageOf(() -> {
            throw new NullPointerException("custom");
        }));
    }

    @Test
    void messageOfFailsWhenNothingIsThrown() {
        assertThrows(AssertionError.class, () -> HelpfulNpeExample.messageOf(() -> "fine"));
    }
}
