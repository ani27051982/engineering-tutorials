package structural.bridge;

/**
 * Concrete implementation: a TV with {@value #CHANNELS} channels, starting at
 * volume {@value #START_VOLUME}.
 *
 * @author Animesh Kumar Dubey
 */
public final class Tv extends AbstractDevice {

    /** Volume of a new TV. */
    public static final int START_VOLUME = 30;
    /** Number of channels. */
    public static final int CHANNELS = 99;

    /** Creates a switched-off TV on channel 1. */
    public Tv() {
        super("Tv", START_VOLUME, CHANNELS);
    }
}
