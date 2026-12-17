package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.messagequeue.http.Json;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The minimal JSON helper used by the HTTP layer.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class JsonTest {

    @Test
    void parsesNestedValues() {
        Map<String, Object> m = Json.parseObject(
                "{\"a\":\"x\\\"y\",\"n\":-12,\"f\":1.5,\"ok\":true,\"z\":null,\"list\":[1,\"two\",[]],\"o\":{\"k\":2}}");
        assertEquals("x\"y", m.get("a"));
        assertEquals(-12L, m.get("n"));
        assertEquals(1.5, m.get("f"));
        assertEquals(true, m.get("ok"));
        assertNull(m.get("z"));
        assertEquals(List.of(1L, "two", List.of()), m.get("list"));
        assertEquals(Map.of("k", 2L), m.get("o"));
        assertEquals(Map.of(), Json.parseObject("  "));
    }

    @Test
    void rejectsInvalidInput() {
        for (String bad : List.of("[1]", "{\"a\":}", "{\"a\":1", "{\"a\":1}x", "{\"a\":\"\\q\"}", "{\"a\":-}",
                "{\"a\":\"unterminated}")) {
            assertThrows(IllegalArgumentException.class, () -> Json.parseObject(bad), bad);
        }
        char[] deep = new char[200];
        Arrays.fill(deep, '[');
        assertThrows(IllegalArgumentException.class, () -> Json.parse(new String(deep)));
    }

    @Test
    void writesInInsertionOrderAndEscapes() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("b", List.of(1, "q\"\n"));
        m.put("a", null);
        m.put("t", true);
        assertEquals("{\"b\":[1,\"q\\\"\\n\"],\"a\":null,\"t\":true}", Json.write(m));
    }
}
