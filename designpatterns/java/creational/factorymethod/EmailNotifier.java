package creational.factorymethod;

/**
 * Sends notifications by e-mail. Formats as {@code [EMAIL] to <to>: <message>}.
 *
 * @author Animesh Kumar Dubey
 */
public final class EmailNotifier implements Notifier {

    /** Creates an e-mail notifier. */
    public EmailNotifier() {
        // stateless
    }

    @Override
    public String channel() {
        return "email";
    }

    @Override
    public String send(String to, String message) {
        Notifier.requireValid(to, message);
        if (!to.contains("@")) {
            throw new IllegalArgumentException("not an e-mail address: " + to);
        }
        return "[EMAIL] to " + to + ": " + message;
    }
}
