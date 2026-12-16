package creational.factorymethod;

/** Sends push notifications to a device token. Formats as {@code [PUSH] to <to>: <message>}. */
public final class PushNotifier implements Notifier {

    /** Creates a push notifier. */
    public PushNotifier() {
        // stateless
    }

    @Override
    public String channel() {
        return "push";
    }

    @Override
    public String send(String to, String message) {
        Notifier.requireValid(to, message);
        return "[PUSH] to " + to + ": " + message;
    }
}
