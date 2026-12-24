package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tutorials.changelog.http.Json;
import com.tutorials.changelog.metrics.LatencyHistogram;
import com.tutorials.changelog.metrics.PrometheusText;
import com.tutorials.changelog.sim.HttpLoadRun;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The small JSON helper, the histogram and the metrics text.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class JsonAndMetricsTest {

    @Test
    void readsAFlatObject() {
        Map<String, Object> m = Json.parseFlat(" { \"a\" : \"x\\n\\t\\r\\b\\f\\\"\\\\\\/\\u00e9\", \"n\":-12,"
                + "\"t\":true,\"f\":false,\"z\":null } ");
        assertEquals("x\n\t\r\b\f\"\\/\u00e9", m.get("a"));
        assertEquals(-12L, m.get("n"));
        assertEquals(true, m.get("t"));
        assertEquals(false, m.get("f"));
        assertTrue(m.containsKey("z") && m.get("z") == null);
        assertEquals(Map.of(), Json.parseFlat("{ }"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{", "[]", "{\"a\"}", "{\"a\":}", "{\"a\":1,}", "{\"a\":1.5}", "{\"a\":{}}", "{a:1}",
        "{\"a\":\"x}", "{\"a\":\"\\x\"}", "{\"a\":\"\\u12\"}", "{\"a\":1 \"b\":2}", "{\"a\":12345678901234567890}",
        "{\"a\":\"line\nbreak\"}"})
    void refusesEverythingElse(String text) {
        assertThrows(IllegalArgumentException.class, () -> Json.parseFlat(text));
    }

    @Test
    void aLongStringDoesNotOverflowTheParser() {
        String value = "x".repeat(200_000);
        assertEquals(value, Json.parseFlat("{\"value\":\"" + value + "\"}").get("value"));
    }

    @Test
    void whatItWritesIsJsonThatARealLibraryReads() throws Exception {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("text", "quote \" backslash \\ newline \n control \u0001");
        value.put("list", new ArrayList<>(Arrays.asList(1, 2.5, true, null)));
        value.put("empty", List.of());
        value.put("none", Map.of());
        value.put("nested", Map.of("k", "v"));
        assertEquals(value, new ObjectMapper().readValue(Json.write(value), Map.class));
    }

    @Test
    void theHistogramGivesPercentilesOfTheRecentSamples() {
        LatencyHistogram h = new LatencyHistogram(100);
        assertEquals(0, h.percentile(0.5));
        assertEquals(0, h.mean());
        for (int i = 1; i <= 200; i++) {
            h.record(i);
        }
        assertEquals(150, h.percentile(0.5), "of 101 to 200");
        assertEquals(199, h.percentile(0.99));
        assertEquals(101, h.percentile(0));
        assertEquals(200, h.count());
        assertEquals(20_100, h.sum());
        assertEquals(100.5, h.mean());
        assertEquals(200, h.max());
    }

    @Test
    void metricsAreInThePrometheusTextFormat() {
        LatencyHistogram h = new LatencyHistogram(4);
        h.record(250);
        h.record(251);
        h.record(20_000_000);
        String text = new PrometheusText().metric("up", "gauge", "Is it up").sample("up", "node=\"a\"", 1)
                .histogram("t_seconds", "Time", h).text();
        List<String> lines = text.lines().toList();
        assertEquals(List.of("# HELP up Is it up", "# TYPE up gauge", "up{node=\"a\"} 1", "# HELP t_seconds Time",
                "# TYPE t_seconds histogram", "t_seconds_bucket{le=\"0.00025\"} 1", "t_seconds_bucket{le=\"0.0005\"} 2"),
                lines.subList(0, 7));
        assertTrue(lines.containsAll(List.of("t_seconds_bucket{le=\"10\"} 2", "t_seconds_bucket{le=\"+Inf\"} 3",
                "t_seconds_sum 20.000501", "t_seconds_count 3")), text);
    }

    @Test
    void aLoadRunWithAProblemFailsTheBuild() {
        HttpLoadRun.Result bad = new HttpLoadRun.Result(3, 1, 1, 1, 1, "0", List.of("stale keys"));
        assertTrue(bad.describe().contains("FAILED [stale keys]"));
        assertThrows(IllegalStateException.class, bad::requireOk);
        HttpLoadRun.Result good = new HttpLoadRun.Result(3, 1, 1, 1, 1, "0", List.of());
        assertTrue(good.describe().contains("metrics agree): OK"));
        good.requireOk();
    }
}
