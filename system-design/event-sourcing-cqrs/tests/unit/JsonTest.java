package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.eventsourcing.http.Json;
import com.tutorials.eventsourcing.support.ManualClock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The tiny JSON helper and the manual clock used by the examples.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class JsonTest {

    @Test
    void parsesFlatObjects() {
        Map<String, Object> parsed = Json.parseObject(" {\"owner\":\"A\\\"da\\u0021\", \"amountCents\": -500, \"ok\":true, \"x\":null} ");
        assertEquals("A\"da!", parsed.get("owner"));
        assertEquals(-500L, parsed.get("amountCents"));
        assertEquals(Boolean.TRUE, parsed.get("ok"));
        assertEquals(Arrays.asList("owner", "amountCents", "ok", "x"), List.copyOf(parsed.keySet()));
        assertEquals(Map.of(), Json.parseObject("{}"));
    }

    @Test
    void rejectsWhatItDoesNotSupport() {
        for (String bad : List.of("", "[]", "{\"a\":1.5}", "{\"a\":1} x", "{\"a\":{}}", "{\"a\":\"unterminated}")) {
            assertThrows(IllegalArgumentException.class, () -> Json.parseObject(bad), bad);
        }
    }

    @Test
    void writesNestedValuesAndEscapes() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("s", "line\n\"q\"");
        m.put("n", 42L);
        m.put("list", List.of(1, true));
        m.put("none", null);
        assertEquals("{\"s\":\"line\\n\\\"q\\\"\",\"n\":42,\"list\":[1,true],\"none\":null}", Json.write(m));
    }

    @Test
    void manualClockMovesOnlyWhenToldOrByItsStep() {
        ManualClock fixed = new ManualClock(Instant.EPOCH);
        assertEquals(Instant.EPOCH, fixed.instant());
        fixed.advance(Duration.ofSeconds(3));
        assertEquals(Instant.ofEpochSecond(3), fixed.instant());
        ManualClock stepping = new ManualClock(Instant.EPOCH, Duration.ofSeconds(1));
        stepping.instant();
        assertEquals(Instant.ofEpochSecond(1), stepping.instant());
        assertThrows(IllegalArgumentException.class, () -> fixed.advance(Duration.ofSeconds(-1)));
    }
}
