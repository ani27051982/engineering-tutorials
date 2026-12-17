package unit.structural.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import structural.bridge.AdvancedRemote;
import structural.bridge.BasicRemote;
import structural.bridge.Device;
import structural.bridge.Radio;
import structural.bridge.Tv;

/**
 * Unit tests for Remote.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class RemoteTest {

    @Test
    void devicesStartOffWithTheirDefaults() {
        assertEquals("Tv: off, volume 30, channel 1", new Tv().status());
        assertEquals("Radio: off, volume 20, channel 1", new Radio().status());
        assertEquals(List.of(99, 5), List.of(new Tv().channelCount(), new Radio().channelCount()));
    }

    @Test
    void deviceClampsVolume() {
        Device tv = new Tv();
        tv.setVolume(250);
        assertEquals(100, tv.volume());
        tv.setVolume(-5);
        assertEquals(0, tv.volume());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 6, -1})
    void deviceRejectsMissingChannelsAndKeepsState(int channel) {
        Device radio = new Radio();
        radio.setChannel(3);
        assertThrows(IllegalArgumentException.class, () -> radio.setChannel(channel));
        assertEquals(3, radio.channel());
    }

    @Test
    void theSameRemoteClassDrivesBothDevices() {
        for (Device device : List.of(new Tv(), new Radio())) {
            BasicRemote remote = new BasicRemote(device);
            remote.togglePower();
            remote.volumeUp();
            assertTrue(device.isEnabled());
            assertEquals(0, device.volume() % BasicRemote.VOLUME_STEP);
            remote.togglePower();
            assertFalse(device.isEnabled());
        }
    }

    @Test
    void buttonsAreIgnoredWhileOff() {
        Tv tv = new Tv();
        AdvancedRemote remote = new AdvancedRemote(tv);
        remote.volumeUp();
        remote.channelDown();
        remote.mute();
        remote.tune(500); // not validated while off
        assertEquals("Tv: off, volume 30, channel 1", tv.status());
    }

    @Test
    void channelsWrapBothWays() {
        Radio radio = new Radio();
        BasicRemote remote = new BasicRemote(radio);
        remote.togglePower();
        remote.channelDown();
        assertEquals(5, radio.channel());
        remote.channelUp();
        assertEquals(1, radio.channel());
    }

    @Test
    void advancedRemoteMutesAndTunes() {
        Tv tv = new Tv();
        AdvancedRemote remote = new AdvancedRemote(tv);
        remote.togglePower();
        remote.mute();
        remote.tune(42);
        assertEquals("Tv: on, volume 0, channel 42", tv.status());
        assertThrows(IllegalArgumentException.class, () -> remote.tune(100));
        assertEquals(42, tv.channel());
        assertSame(tv, remote.device());
    }

    @Test
    void powerCycleKeepsVolumeAndChannel() {
        Radio radio = new Radio();
        BasicRemote remote = new BasicRemote(radio);
        remote.togglePower();
        remote.channelUp();
        remote.volumeUp();
        remote.togglePower();
        remote.togglePower();
        assertEquals("Radio: on, volume 30, channel 2", radio.status());
    }

    @Test
    void aRemoteNeedsADevice() {
        assertThrows(IllegalArgumentException.class, () -> new BasicRemote(null));
    }
}
