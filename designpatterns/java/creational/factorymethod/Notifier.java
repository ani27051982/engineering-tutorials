package creational.factorymethod;

/**
 * The product interface of the Factory Method lesson: something that can deliver a message.
 * Callers depend only on this type, never on {@link EmailNotifier} and friends.
 *
 * @author Animesh Kumar Dubey
 */
public interface Notifier {

    /**
     * The channel name this notifier serves, for example {@code "email"}.
     *
     * @return lower-case channel name
     */
    String channel();

    /**
     * Delivers a message. The tutorial does no real I/O and returns what would be sent.
     *
     * @param to recipient address, phone number or device token; must not be blank
     * @param message message body; must not be null
     * @return a formatted line describing the delivery
     * @throws IllegalArgumentException if the recipient is blank or the message is null
     */
    String send(String to, String message);

    /**
     * Shared argument check used by every notifier.
     *
     * @param to recipient to validate
     * @param message message to validate
     * @throws IllegalArgumentException if either argument is invalid
     */
    static void requireValid(String to, String message) {
        if (to == null || to.isBlank()) {
            throw new IllegalArgumentException("recipient must not be blank");
        }
        if (message == null) {
            throw new IllegalArgumentException("message must not be null");
        }
    }
}
