package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import structural.bridge.AdvancedRemote;
import structural.bridge.BasicRemote;
import structural.bridge.Device;
import structural.bridge.Radio;
import structural.bridge.Tv;

/**
 * bridge.json, plus named bugs of the Bridge lesson.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BridgeRegressionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final JsonNode FIXTURE = Fixtures.load("bridge");

    private static Device device(String kind) {
        return switch (kind) {
            case "tv" -> new Tv();
            case "radio" -> new Radio();
            default -> throw new AssertionError("unknown device " + kind);
        };
    }

    /** Presses one button; a button the remote does not have is an error, like a missing method. */
    private static Object press(BasicRemote remote, JsonNode op) {
        try {
            switch (op.get(0).asText()) {
                case "power" -> remote.togglePower();
                case "volume_up" -> remote.volumeUp();
                case "volume_down" -> remote.volumeDown();
                case "channel_up" -> remote.channelUp();
                case "channel_down" -> remote.channelDown();
                case "mute" -> {
                    if (!(remote instanceof AdvancedRemote advanced)) {
                        return Fixtures.ERROR;
                    }
                    advanced.mute();
                }
                case "tune" -> {
                    if (!(remote instanceof AdvancedRemote advanced)) {
                        return Fixtures.ERROR;
                    }
                    advanced.tune(op.get(1).asInt());
                }
                default -> throw new AssertionError("unknown button " + op);
            }
        } catch (IllegalArgumentException e) {
            return Fixtures.ERROR;
        }
        return remote.device().status();
    }

    @Test
    void deviceDefaultsMatchTheFixture() {
        assertEquals(FIXTURE.get("volume_step").asInt(), BasicRemote.VOLUME_STEP);
        for (String kind : List.of("tv", "radio")) {
            JsonNode spec = FIXTURE.get("devices").get(kind);
            Device d = device(kind);
            assertEquals(List.of(spec.get("name").asText(), spec.get("volume").asInt(), spec.get("channels").asInt()),
                    List.of(d.name(), d.volume(), d.channelCount()));
        }
    }

    @TestFactory
    Stream<DynamicTest> bridgeCases() {
        return StreamSupport.stream(FIXTURE.get("cases").spliterator(), false)
                .map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
                    Device d = device(c.get("device").asText());
                    BasicRemote remote = "advanced".equals(c.get("remote").asText())
                            ? new AdvancedRemote(d) : new BasicRemote(d);
                    List<Object> got = new ArrayList<>();
                    c.get("ops").forEach(op -> got.add(press(remote, op)));
                    assertEquals(c.get("expected").toString(), MAPPER.valueToTree(got).toString());
                }));
    }

    @Test
    void channelDownFromTheFirstChannelWrapsInsteadOfReachingZero() {
        // Bug: (channel - 2) % count + 1 is 0 for channel 1 in Java, because % keeps the sign.
        Radio radio = new Radio();
        BasicRemote remote = new BasicRemote(radio);
        remote.togglePower();
        remote.channelDown();
        assertEquals(radio.channelCount(), radio.channel());
    }

    @Test
    void volumeUpNearTheTopClampsInsteadOfOvershooting() {
        // Bug: a remote that kept its own copy of the volume pushed it to 105.
        Tv tv = new Tv();
        tv.setVolume(95);
        BasicRemote remote = new BasicRemote(tv);
        remote.togglePower();
        remote.volumeUp();
        assertEquals(100, tv.volume());
    }
}
