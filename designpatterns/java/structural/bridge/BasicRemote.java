package structural.bridge;

/**
 * The abstraction side of the Bridge: user-facing buttons built only from {@link Device}
 * operations. The {@code device} field is the bridge; any device fits.
 *
 * <p>While the device is off every button except power is ignored, as on a real remote. That rule
 * lives here, in the abstraction, so every device gets it without repeating it.
 *
 * @author Animesh Kumar Dubey
 */
public class BasicRemote {

    /** How much one press of volume up or down changes the volume. */
    public static final int VOLUME_STEP = 10;

    /** The implementation this remote talks to. */
    protected final Device device;

    /**
     * Bridges a remote to a device.
     *
     * @param device any device, not null
     * @throws IllegalArgumentException if {@code device} is null
     */
    public BasicRemote(Device device) {
        if (device == null) {
            throw new IllegalArgumentException("a remote needs a device");
        }
        this.device = device;
    }

    /**
     * The device this remote controls.
     *
     * @return the device
     */
    public final Device device() {
        return device;
    }

    /** Switches the device on if it is off, off if it is on. */
    public final void togglePower() {
        if (device.isEnabled()) {
            device.disable();
        } else {
            device.enable();
        }
    }

    /** Raises the volume by {@link #VOLUME_STEP}; the device clamps at 100. */
    public final void volumeUp() {
        if (device.isEnabled()) {
            device.setVolume(device.volume() + VOLUME_STEP);
        }
    }

    /** Lowers the volume by {@link #VOLUME_STEP}; the device clamps at 0. */
    public final void volumeDown() {
        if (device.isEnabled()) {
            device.setVolume(device.volume() - VOLUME_STEP);
        }
    }

    /** Next channel; after the last channel comes channel 1. */
    public final void channelUp() {
        if (device.isEnabled()) {
            device.setChannel(device.channel() == device.channelCount() ? 1 : device.channel() + 1);
        }
    }

    /** Previous channel; before channel 1 comes the last channel. */
    public final void channelDown() {
        if (device.isEnabled()) {
            // Explicit wrap: (channel - 2) % count is negative for channel 1 in Java.
            device.setChannel(device.channel() == 1 ? device.channelCount() : device.channel() - 1);
        }
    }
}
