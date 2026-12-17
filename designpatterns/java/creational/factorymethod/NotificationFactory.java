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
}
