package structural.bridge;

/**
 * A refined abstraction: extends the remote with mute and direct tuning, still
 * for any device.
 *
 * @author Animesh Kumar Dubey
 */
public final class AdvancedRemote extends BasicRemote {

    /**
     * Bridges an advanced remote to a device.
     *
     * @param device any device, not null
     * @throws IllegalArgumentException if {@code device} is null
     */
    public AdvancedRemote(Device device) {
        super(device);
    }

    /** Sets the volume to 0 (ignored while the device is off). */
    public void mute() {
        if (device.isEnabled()) {
            device.setVolume(0);
        }
    }

    /**
     * Jumps straight to a channel (ignored, and not validated, while the device is off).
     *
     * @param channel the channel number
     * @throws IllegalArgumentException if the device has no such channel
     */
    public void tune(int channel) {
        if (device.isEnabled()) {
            device.setChannel(channel);
        }
    }
}
