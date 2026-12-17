package structural.bridge;

/**
 * State and rules shared by the concrete devices. A subclass only picks a name, a starting volume
 * and a channel count; clamping and channel validation are written once, here.
 *
 * @author Animesh Kumar Dubey
 */
public abstract class AbstractDevice implements Device {

    private final String name;
    private final int channelCount;
    private boolean enabled;
    private int volume;
    private int channel = 1;

    /**
     * Creates a switched-off device on channel 1.
     *
     * @param name display name
     * @param startVolume volume when new, 0..100
     * @param channelCount number of channels, at least 1
     */
    protected AbstractDevice(String name, int startVolume, int channelCount) {
        this.name = name;
        this.channelCount = channelCount;
        setVolume(startVolume);
    }

    @Override
    public final String name() {
        return name;
    }

    @Override
    public final boolean isEnabled() {
        return enabled;
    }

    @Override
    public final void enable() {
        enabled = true;
    }

    @Override
    public final void disable() {
        enabled = false;
    }

    @Override
    public final int volume() {
        return volume;
    }

    @Override
    public final void setVolume(int volume) {
        this.volume = Math.max(0, Math.min(100, volume));
    }

    @Override
    public final int channel() {
        return channel;
    }

    @Override
    public final void setChannel(int channel) {
        if (channel < 1 || channel > channelCount) {
            throw new IllegalArgumentException(name + " has no channel " + channel + " (1.." + channelCount + ")");
        }
        this.channel = channel;
    }

    @Override
    public final int channelCount() {
        return channelCount;
    }

    @Override
    public final String status() {
        return name + ": " + (enabled ? "on" : "off") + ", volume " + volume + ", channel " + channel;
    }
}
