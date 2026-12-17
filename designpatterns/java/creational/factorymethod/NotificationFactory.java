package creational.factorymethod;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Creates {@link Notifier}s by channel name: the Factory Method pattern.
 *
 * <p>Callers ask for {@code "email"} and get "something that implements {@link Notifier}"
 * without knowing (or importing) the concrete class. Adding a channel means registering one more
 * constructor reference; no caller changes (open/closed principle).
 *
 * <p>The table maps names to {@link Supplier}s rather than to shared instances so every
 * {@link #create(String)} call returns a new object, which matters once notifiers hold state
 * (connections, rate limiters).
 *
 * @author Animesh Kumar Dubey
 */
public final class NotificationFactory {

    /** Channel name to constructor; insertion order keeps {@link #channels()} predictable. */
    private final Map<String, Supplier<Notifier>> creators = new LinkedHashMap<>();

    /** Creates a factory that knows the three built-in channels: email, sms and push. */
    public NotificationFactory() {
        register("email", EmailNotifier::new);
        register("sms", SmsNotifier::new);
        register("push", PushNotifier::new);
    }

    /**
     * Adds or replaces a channel.
     *
     * @param channel channel name; matched case-insensitively
     * @param creator constructor for that channel's notifier
     * @throws IllegalArgumentException if the channel is blank or the creator is null
     */
    public void register(String channel, Supplier<Notifier> creator) {
        if (creator == null) {
            throw new IllegalArgumentException("creator must not be null");
        }
        creators.put(normalise(channel), creator);
    }

    /**
     * The factory method: builds a notifier for the given channel.
     *
     * @param channel channel name such as {@code "email"}, {@code "SMS"} or {@code " push "}
     * @return a new notifier for that channel
     * @throws IllegalArgumentException if the channel is unknown or blank
     */
    public Notifier create(String channel) {
        Supplier<Notifier> creator = creators.get(normalise(channel));
        if (creator == null) {
            throw new IllegalArgumentException("unknown channel: " + channel);
        }
        return creator.get();
    }

    /**
     * Lists the registered channel names.
     *
     * @return channel names in registration order
     */
    public List<String> channels() {
        return List.copyOf(creators.keySet());
    }

    private static String normalise(String channel) {
        if (channel == null || channel.isBlank()) {
            throw new IllegalArgumentException("channel must not be blank");
        }
        return channel.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * Runnable demo of the Factory Method lesson: the caller asks for a channel by name and gets a
     * {@link Notifier} without naming a concrete class; a new channel is registered at run time;
     * an unknown channel is rejected.
     *
     * <p>Run from {@code designpatterns/java}:
     * {@code make run CLASS=creational.factorymethod.NotificationFactory}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Factory Method: NotificationFactory ==");
        NotificationFactory factory = new NotificationFactory();
        System.out.println("channels() -> " + factory.channels());
        // Names are trimmed and case-insensitive, so user input like " SMS " still works.
        for (String channel : List.of("email", " SMS ", "push")) {
            Notifier notifier = factory.create(channel);
            System.out.println("create(\"" + channel + "\") -> " + notifier.getClass().getSimpleName()
                    + ": " + notifier.send("ann@example.com", "Your order shipped"));
        }
        String longText = "x".repeat(200);
        String sms = factory.create("sms").send("+15550100", longText);
        // SMS has a hard length limit, so this notifier (and only this one) truncates the text.
        System.out.println("sms with a 200-char message -> text part has "
                + sms.substring(sms.indexOf(": ") + 2).length() + " chars (MAX_LENGTH "
                + SmsNotifier.MAX_LENGTH + ")");
        // Open for extension: a new channel needs a registration, not an edit of the factory.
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
        System.out.println("register(slack) -> channels " + factory.channels() + ", "
                + factory.create("slack").send("#ops", "deploy done"));
        try {
            factory.create("fax");
        } catch (IllegalArgumentException e) {
            System.out.println("create(\"fax\") -> error: " + e.getMessage());
        }
    }
}
