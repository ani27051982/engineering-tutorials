package unit.creational.factorymethod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import creational.factorymethod.EmailNotifier;
import creational.factorymethod.NotificationFactory;
import creational.factorymethod.Notifier;
import creational.factorymethod.PushNotifier;
import creational.factorymethod.SmsNotifier;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for NotificationFactory.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class NotificationFactoryTest {

    private final NotificationFactory factory = new NotificationFactory();

    @Test
    void createsTheRightTypePerChannel() {
        assertInstanceOf(EmailNotifier.class, factory.create("email"));
        assertInstanceOf(SmsNotifier.class, factory.create("sms"));
        assertInstanceOf(PushNotifier.class, factory.create("push"));
    }

    @Test
    void channelNamesAreCaseInsensitiveAndTrimmed() {
        assertEquals("sms", factory.create("  SMS ").channel());
    }

    @Test
    void eachCallReturnsANewObject() {
        assertNotSame(factory.create("email"), factory.create("email"));
    }

    @Test
    void sendFormatsPerChannel() {
        assertEquals("[EMAIL] to ann@example.com: hi", factory.create("email").send("ann@example.com", "hi"));
        assertEquals("[SMS] to +15550100: hi", factory.create("sms").send("+15550100", "hi"));
        assertEquals("[PUSH] to device-1: hi", factory.create("push").send("device-1", "hi"));
    }

    @Test
    void unknownChannelIsAnError() {
        assertThrows(IllegalArgumentException.class, () -> factory.create("pigeon"));
        assertThrows(IllegalArgumentException.class, () -> factory.create(""));
        assertThrows(IllegalArgumentException.class, () -> factory.create(null));
    }

    @Test
    void invalidRecipientIsAnError() {
        assertThrows(IllegalArgumentException.class, () -> factory.create("email").send("not-an-email", "x"));
        assertThrows(IllegalArgumentException.class, () -> factory.create("sms").send(" ", "x"));
        assertThrows(IllegalArgumentException.class, () -> factory.create("push").send("d", null));
    }

    @Test
    void longSmsIsTruncatedToOneSegment() {
        String sent = factory.create("sms").send("+1", "x".repeat(200));
        String body = sent.substring("[SMS] to +1: ".length());
        assertEquals(SmsNotifier.MAX_LENGTH, body.length());
        assertEquals("...", body.substring(body.length() - 3));
    }

    @Test
    void newChannelsCanBeRegisteredWithoutChangingCallers() {
        factory.register("slack", () -> new Notifier() {
            @Override
            public String channel() {
                return "slack";
            }

            @Override
            public String send(String to, String message) {
                return "[SLACK] to " + to + ": " + message;
            }
        });
        assertEquals("[SLACK] to #ops: up", factory.create("Slack").send("#ops", "up"));
        assertEquals(List.of("email", "sms", "push", "slack"), factory.channels());
    }

    @Test
    void longSmsIsNotCutInsideAnEmoji() {
        // An emoji is two chars in Java; half of one is not a character and arrives as "?".
        String sent = factory.create("sms").send("+1", "x".repeat(156) + "\uD83D\uDE00" + "x".repeat(50));
        assertEquals("[SMS] to +1: " + "x".repeat(156) + "...", sent);
    }
}
