package structural.bridge;

/**
 * Concrete implementation: a radio with {@value #CHANNELS} preset stations,
 * starting at volume {@value #START_VOLUME}.
 *
 * @author Animesh Kumar Dubey
 */
public final class Radio extends AbstractDevice {

    /** Volume of a new radio. */
    public static final int START_VOLUME = 20;
    /** Number of preset stations. */
    public static final int CHANNELS = 5;

    /** Creates a switched-off radio on preset 1. */
    public Radio() {
        super("Radio", START_VOLUME, CHANNELS);
    }
}
