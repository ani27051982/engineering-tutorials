package structural.bridge;

/**
 * The implementation side of the Bridge: what every device can do, in primitive operations.
 * Remotes are written against this interface only, so any remote drives any device.
 *
 * <p>Invariants: {@code 0 <= volume() <= 100} and {@code 1 <= channel() <= channelCount()}.
 *
 * @author Animesh Kumar Dubey
 */
public interface Device {

    /**
     * Display name used by {@link #status()}.
     *
     * @return for example {@code "Tv"}
     */
    String name();

    /**
     * Whether the device is switched on.
     *
     * @return true when on
     */
    boolean isEnabled();

    /** Switches the device on (no-op when already on). */
    void enable();

    /** Switches the device off (no-op when already off). Volume and channel are kept. */
    void disable();

    /**
     * Current volume.
     *
     * @return 0..100
     */
    int volume();

    /**
     * Sets the volume, clamped to 0..100. The device clamps because its physical range is its own
     * business; callers may ask for anything.
     *
     * @param volume the wanted volume, any value
     */
    void setVolume(int volume);

    /**
     * Current channel.
     *
     * @return 1..{@link #channelCount()}
     */
    int channel();

    /**
     * Tunes to a channel.
     *
     * @param channel 1..{@link #channelCount()}
     * @throws IllegalArgumentException if the device has no such channel; nothing changes
     */
    void setChannel(int channel);

    /**
     * How many channels exist.
     *
     * @return the highest channel number
     */
    int channelCount();

    /**
     * One-line summary of the device state.
     *
     * @return for example {@code Tv: on, volume 30, channel 1}
     */
    String status();
}
