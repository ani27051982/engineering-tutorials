package unit.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java20.preview.patternswitch.JsonRenderer;
import com.tutorials.java20.preview.patternswitch.JsonRenderer.JArray;
import com.tutorials.java20.preview.patternswitch.JsonRenderer.JBool;
import com.tutorials.java20.preview.patternswitch.JsonRenderer.JNull;
import com.tutorials.java20.preview.patternswitch.JsonRenderer.JNumber;
import com.tutorials.java20.preview.patternswitch.JsonRenderer.JObject;
import com.tutorials.java20.preview.patternswitch.JsonRenderer.JString;
import com.tutorials.java20.preview.patternswitch.JsonRenderer.Light;
import com.tutorials.java20.preview.patternswitch.JsonRenderer.Result;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link JsonRenderer} (JEP 433, fourth preview in Java 20): exhaustive switches
 * over a sealed hierarchy, record patterns with guards, case null, generic inference and enums.
 * Needs JDK 20 with the enable-preview flag, so it only runs in CI.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class JsonRendererTest {

    @Test
    void rendersEveryKindOfValue() {
        assertEquals("null", JsonRenderer.render(new JNull()));
        assertEquals("true", JsonRenderer.render(new JBool(true)));
        assertEquals("28", JsonRenderer.render(new JNumber(28)));
        assertEquals("9.5", JsonRenderer.render(new JNumber(9.5)));
        assertEquals("\"say \\\"hi\\\"\"", JsonRenderer.render(new JString("say \"hi\"")));
        assertEquals("[1,[]]", JsonRenderer.render(new JArray(List.of(new JNumber(1), new JArray(List.of())))));
    }

    @Test
    void objectMembersAreSortedByName() {
        assertEquals("{\"a\":1,\"b\":{}}",
                JsonRenderer.render(new JObject(Map.of("b", new JObject(Map.of()), "a", new JNumber(1)))));
    }

    /** A cast to long stops at Long.MAX_VALUE, so whole numbers beyond it keep Double.toString. */
    @Test
    void wholeNumbersBeyondLongKeepTheirValue() {
        assertEquals("1.0E300", JsonRenderer.render(new JNumber(1e300)));
        assertEquals("-1.0E20", JsonRenderer.render(new JNumber(-1e20)));
        assertEquals("-9223372036854775808", JsonRenderer.render(new JNumber(Long.MIN_VALUE)));
        assertEquals("9.223372036854776E18", JsonRenderer.render(new JNumber(0x1p63)));
    }

    /** RFC 8259: the backslash and the control characters must be escaped too, also in names. */
    @Test
    void stringsAndNamesAreEscaped() {
        assertEquals("\"C:\\\\tmp\"", JsonRenderer.render(new JString("C:\\tmp")));
        assertEquals("\"a\\u000ab\\u0009c\"", JsonRenderer.render(new JString("a\nb\tc")));
        assertEquals("{\"x\\\"y\":null}", JsonRenderer.render(new JObject(Map.of("x\"y", new JNull()))));
    }

    /** RFC 8259, section 6: "Infinity and NaN are not permitted", so no JNumber can hold them. */
    @Test
    void numbersThatJsonCannotWriteAreRejected() {
        for (double value : new double[] {Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN}) {
            assertThrows(IllegalArgumentException.class, () -> new JNumber(value));
        }
        assertEquals("1.7976931348623157E308", JsonRenderer.render(new JNumber(Double.MAX_VALUE)));
    }

    @Test
    void guardsAndCaseNullInDescribe() {
        assertEquals("Java null (not JSON null)", JsonRenderer.describe(null));
        assertEquals("an empty JSON string", JsonRenderer.describe(new JString("")));
        assertEquals("an empty JSON array", JsonRenderer.describe(new JArray(List.of())));
        assertEquals("a JSON array of 2", JsonRenderer.describe(new JArray(List.of(new JNull(), new JNull()))));
        assertEquals("JSON JString \"x\"", JsonRenderer.describe(new JString("x")));
        assertEquals("a Java string, not JSON yet", JsonRenderer.describe("{}"));
        assertEquals("not JSON: Integer", JsonRenderer.describe(42));
    }

    @Test
    void stringsAreCollectedDepthFirst() {
        JObject doc = new JObject(Map.of("b", new JArray(List.of(new JString("x"), new JNumber(1))), "a", new JString("y")));
        assertEquals(List.of("y", "x"), JsonRenderer.strings(doc));
    }

    @Test
    void genericResultIsUnwrappedWithInferredPatterns() {
        assertEquals("ok: saved", JsonRenderer.unwrap(new Result.Ok<>("saved")));
        assertEquals("error: disk full", JsonRenderer.unwrap(new Result.Err<>("disk full")));
    }

    @Test
    void enumSwitchIsExhaustive() {
        assertEquals(Light.GREEN, JsonRenderer.next(Light.RED));
        assertEquals(Light.AMBER, JsonRenderer.next(Light.GREEN));
        assertEquals(Light.RED, JsonRenderer.next(Light.AMBER));
    }

    @Test
    void nullSelectorWithoutCaseNullThrows() {
        assertThrows(NullPointerException.class, () -> JsonRenderer.renderNullable(null));
    }
}
