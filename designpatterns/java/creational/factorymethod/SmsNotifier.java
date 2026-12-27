package creational.factorymethod;

/**
 * Sends notifications by SMS. A single SMS holds {@value #MAX_LENGTH} characters, so longer
 * messages are cut and end in {@code "..."}. Formats as {@code [SMS] to <to>: <message>}.
 *
 * @author Animesh Kumar Dubey
 */
public final class SmsNotifier implements Notifier {

    /** Maximum characters in one SMS segment. */
    public static final int MAX_LENGTH = 160;

    /** Creates an SMS notifier. */
    public SmsNotifier() {
        // stateless
    }

    @Override
    public String channel() {
        return "sms";
    }

    @Override
    public String send(String to, String message) {
        Notifier.requireValid(to, message);
        String body = message;
        if (message.length() > MAX_LENGTH) {
            int end = MAX_LENGTH - 3;
            if (Character.isHighSurrogate(message.charAt(end - 1))) {
                end--; // an emoji is two chars: never keep only its first half
            }
            body = message.substring(0, end) + "...";
        }
        return "[SMS] to " + to + ": " + body;
    }
}
