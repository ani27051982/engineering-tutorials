package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import behavioral.observer.EventBus;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import structural.bridge.AdvancedRemote;
import structural.bridge.BasicRemote;
import structural.bridge.Radio;
import structural.bridge.Tv;

/**
 * Bridge + Observer: two remotes publish the device status after every press on one EventBus; a
 * display subscriber never knows which remote or device produced it.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class RemoteEventsTest {

    @Test
    void pressesOnAnyRemoteReachTheDisplay() {
        EventBus<String> bus = new EventBus<>();
        List<String> display = new ArrayList<>();
        bus.subscribe((topic, status) -> display.add(status), "device.status");
        BasicRemote tvRemote = new BasicRemote(new Tv());
        AdvancedRemote radioRemote = new AdvancedRemote(new Radio());
        Runnable publishTv = () -> bus.publish("device.status", tvRemote.device().status());
        Runnable publishRadio = () -> bus.publish("device.status", radioRemote.device().status());

        tvRemote.togglePower();
        publishTv.run();
        radioRemote.togglePower();
        publishRadio.run();
        radioRemote.tune(4);
        publishRadio.run();
        tvRemote.channelDown();
        publishTv.run();
        radioRemote.mute();
        publishRadio.run();

        assertEquals(List.of("Tv: on, volume 30, channel 1", "Radio: on, volume 20, channel 1",
                "Radio: on, volume 20, channel 4", "Tv: on, volume 30, channel 99", "Radio: on, volume 0, channel 4"),
                display);
    }
}
