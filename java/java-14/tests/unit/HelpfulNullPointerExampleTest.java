package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java14.helpfulnpe.HelpfulNullPointerExample;
import com.tutorials.java14.helpfulnpe.HelpfulNullPointerExample.Customer;
import com.tutorials.java14.helpfulnpe.HelpfulNullPointerExample.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for helpful NPE messages (JEP 358). Surefire starts the test JVM with
 * {@code -XX:+ShowCodeDetailsInExceptionMessages} (see pom.xml), so the messages are present.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class HelpfulNullPointerExampleTest {

    /** The test JVM really runs with the flag on (otherwise the other tests mean nothing). */
    @Test
    void flagIsOnInTheTestJvm() {
        assertTrue(HelpfulNullPointerExample.helpfulMessagesEnabled());
    }

    /** A field read through a chain names the null link. */
    @Test
    void fieldReadNamesTheNullPath() {
        assertEquals("Cannot read field \"name\" because \"order.customer\" is null",
                HelpfulNullPointerExample.messageOf(() -> HelpfulNullPointerExample.customerName(new Order(null))));
    }

    /** A call on a null return value names the method that returned null. */
    @Test
    void invokeOnNullReturnValue() {
        String message = HelpfulNullPointerExample.messageOf(
                () -> HelpfulNullPointerExample.nicknameLength(new Customer("Ada")));
        assertTrue(message.startsWith("Cannot invoke \"String.length()\" because the return value of"), message);
        assertTrue(message.endsWith("Customer.nickname()\" is null"), message);
    }

    /** Array load and field store have their own wording. */
    @Test
    void arrayLoadAndFieldStore() {
        assertEquals("Cannot load from int array because \"values\" is null",
                HelpfulNullPointerExample.messageOf(() -> HelpfulNullPointerExample.first(null)));
        assertEquals("Cannot assign field \"name\" because \"customer\" is null",
                HelpfulNullPointerExample.messageOf(() -> HelpfulNullPointerExample.rename(null, "x")));
    }

    /** Unboxing names the hidden intValue() call. */
    @Test
    void unboxingNamesIntValue() {
        assertEquals("Cannot invoke \"java.lang.Integer.intValue()\" because \"boxed\" is null",
                HelpfulNullPointerExample.messageOf(() -> HelpfulNullPointerExample.unbox(null)));
    }

    /** An explicit message from code is kept as it is. */
    @Test
    void explicitMessagesAreKept() {
        assertEquals("id", HelpfulNullPointerExample.messageOf(() -> java.util.Objects.requireNonNull(null, "id")));
    }

    /** Non-null input: no exception, normal result. */
    @Test
    void happyPaths() {
        assertEquals("Ada", HelpfulNullPointerExample.customerName(new Order(new Customer("Ada"))));
        assertEquals(7, HelpfulNullPointerExample.first(new int[] {7}));
    }

    /** messageOf refuses an action that does not throw. */
    @Test
    void messageOfNeedsAnNpe() {
        assertThrows(IllegalStateException.class, () -> HelpfulNullPointerExample.messageOf(() -> { }));
    }

    /** With real objects the same helpers simply work: no NPE without a null. */
    @Test
    void helpersWorkWithoutNulls() {
        Customer customer = new Customer("Ada");
        HelpfulNullPointerExample.rename(customer, "Grace");
        assertEquals("Grace", customer.name);
        assertEquals("Grace", HelpfulNullPointerExample.customerName(new Order(customer)));
        assertEquals(7, HelpfulNullPointerExample.unbox(7));
        assertEquals(3, HelpfulNullPointerExample.first(new int[] {3, 4}));
    }
}
