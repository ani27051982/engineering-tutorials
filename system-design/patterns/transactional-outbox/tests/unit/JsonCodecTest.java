package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.outbox.http.Json;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The small JSON codec the HTTP layer uses: escapes, numbers, nesting limits, error messages.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class JsonCodecTest {

    @Test
    void escapesControlCharactersAndRoundTripsThem() {
        String raw = "q\" b\\ n\n r\r t\t bell\u0007";
        String json = Json.write(raw);
        assertEquals("\"q\\\" b\\\\ n\\n r\\r t\\t bell\\u0007\"", json);
        assertEquals(raw, Json.parse(json));
    }

    @Test
    void readsEveryEscapeSequence() {
        assertEquals("a\nb\rc\td\be\ff/g\\h\"i\u00e9", Json.parse("\"a\\nb\\rc\\td\\be\\ff\\/g\\\\h\\\"i\\u00e9\""));
    }

    @Test
    void rejectsBrokenStrings() {
        assertThrows(IllegalArgumentException.class, () -> Json.parse("\"abc"));
        assertThrows(IllegalArgumentException.class, () -> Json.parse("\"abc\\"));
        assertThrows(IllegalArgumentException.class, () -> Json.parse("\"\\u12\""));
        assertThrows(IllegalArgumentException.class, () -> Json.parse("\"\\uzzzz\""));
        assertThrows(IllegalArgumentException.class, () -> Json.parse("\"\\q\""));
        assertThrows(IllegalArgumentException.class, () -> Json.parse("{1:2}"));
    }

    @Test
    void readsIntegersFractionsAndExponents() {
        assertEquals(42L, Json.parse("42"));
        assertEquals(-7L, Json.parse(" -7 "));
        assertEquals(2.5, Json.parse("2.5"));
        assertEquals(1500.0, Json.parse("1.5e3"));
        assertEquals(0.015, Json.parse("1.5E-2"));
        assertEquals(200.0, Json.parse("2e+2"));
        assertThrows(IllegalArgumentException.class, () -> Json.parse("-"));
        assertThrows(IllegalArgumentException.class, () -> Json.parse("99999999999999999999"));
        assertThrows(IllegalArgumentException.class, () -> Json.parse("nope"));
    }

    @Test
    void readsLiteralsAndEmptyContainers() {
        assertEquals(true, Json.parse("true"));
        assertEquals(false, Json.parse("false"));
        assertNull(Json.parse("null"));
        assertEquals(Map.of(), Json.parse("{ }"));
        assertEquals(List.of(), Json.parse("[ ]"));
        assertEquals(Arrays.asList(1L, null, "x"), Json.parse("[1, null, \"x\"]"));
    }

    @Test
    void reportsWhereTheInputIsWrong() {
        IllegalArgumentException trailing = assertThrows(IllegalArgumentException.class, () -> Json.parse("{} x"));
        assertTrue(trailing.getMessage().contains("trailing"), trailing.getMessage());
        assertThrows(IllegalArgumentException.class, () -> Json.parse(""));
        assertThrows(IllegalArgumentException.class, () -> Json.parse("[1, 2"));
        assertThrows(IllegalArgumentException.class, () -> Json.parse("{\"a\" 1}"));
        IllegalArgumentException deep = assertThrows(IllegalArgumentException.class,
                () -> Json.parse("[".repeat(100) + "]".repeat(100)));
        assertTrue(deep.getMessage().contains("nested"), deep.getMessage());
    }

    @Test
    void parseObjectTreatsBlankAsEmptyAndRejectsNonObjects() {
        assertEquals(Map.of(), Json.parseObject(null));
        assertEquals(Map.of(), Json.parseObject("   "));
        assertEquals(Map.of("a", 1L), Json.parseObject("{\"a\":1}"));
        assertThrows(IllegalArgumentException.class, () -> Json.parseObject("[1]"));
    }

    @Test
    void writesMapsInIterationOrderAndOtherValuesAsStrings() {
        Map<String, Object> unordered = new LinkedHashMap<>();
        unordered.put("b", 2);
        unordered.put("a", List.of(true, 1.5));
        unordered.put("c", null);
        assertEquals("{\"b\":2,\"a\":[true,1.5],\"c\":null}", Json.write(unordered));
        assertEquals("\"PT1S\"", Json.write(java.time.Duration.ofSeconds(1)));
    }

    @Test
    void refusesWhatOnlyLooksLikeJson() {
        for (String bad : List.of("\u0661\u0662", "01", "-01", "1.", "1.e3", "2e", "2e+", "\"\\u+123\"", "\"a\nb\"",
                "\u000b1", "\u20281")) {
            assertThrows(IllegalArgumentException.class, () -> Json.parse(bad), bad);
        }
        assertEquals(0L, Json.parse("0"));
        assertEquals(0.5, Json.parse("0.5"));
    }
}
