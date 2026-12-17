package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java20.halfprecision.HalfPrecision;
import com.tutorials.java20.urlfactory.UrlFactory;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Scanner;
import java.util.TreeMap;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration of the standard Java 20 APIs in a small access-log report: lines are found with
 * {@code Scanner.findAll} and read through the new by-name {@link MatchResult} methods, request
 * targets become URLs through {@code URI.toURL()} (the constructors are deprecated), and the
 * latencies are stored as half-precision floats ({@code Float.floatToFloat16}) to halve memory.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class AccessLogReportIntegrationTest {

    private static final Pattern LINE = Pattern.compile(
            "(?<method>GET|POST) (?<path>/\\S*) (?<status>\\d{3}) (?<millis>\\d+(?:\\.\\d+)?)ms");

    private static final String LOG = """
            GET /index.html 200 12.5ms
            POST /api/orders?id=7 201 48ms
            garbage line that does not match
            GET /missing 404 3.25ms
            GET /api/orders?id=8 200 51.5ms
            """;

    /** One parsed request. */
    record Request(String method, URL url, int status, short latencyFp16) {
    }

    /** Parses every matching line; each MatchResult is read by group name (Java 20). */
    static List<Request> parse(String log) throws Exception {
        List<Request> requests = new ArrayList<>();
        try (Scanner scanner = new Scanner(log)) {
            for (MatchResult r : scanner.findAll(LINE).toList()) {
                URL url = UrlFactory.fromText("https://shop.example" + r.group("path"));
                short latency = Float.floatToFloat16(Float.parseFloat(r.group("millis")));
                requests.add(new Request(r.group("method"), url, Integer.parseInt(r.group("status")), latency));
            }
        }
        return requests;
    }

    @Test
    void reportGroupsRequestsByPathAndStatus() throws Exception {
        List<Request> requests = parse(LOG);
        assertEquals(4, requests.size(), "the garbage line is skipped");

        Map<String, Integer> byPath = new TreeMap<>();
        for (Request request : requests) {
            byPath.merge(request.url().getPath(), 1, Integer::sum);
        }
        assertEquals(Map.of("/api/orders", 2, "/index.html", 1, "/missing", 1), byPath);
        assertEquals("id=7", requests.get(1).url().getQuery());
        assertEquals(1, requests.stream().filter(r -> r.status() >= 400).count());
    }

    @Test
    void latenciesSurviveHalfPrecisionStorage() throws Exception {
        List<Request> requests = parse(LOG);
        short[] packed = new short[requests.size()];
        for (int i = 0; i < packed.length; i++) {
            packed[i] = requests.get(i).latencyFp16();
        }
        float[] latencies = HalfPrecision.unpack(packed);
        // These values are exact in FP16 (few significant bits), so nothing is lost.
        assertEquals(12.5f, latencies[0]);
        assertEquals(3.25f, latencies[2]);
        float total = 0;
        for (float latency : latencies) {
            total += latency;
        }
        assertEquals(115.25f, total);
        assertTrue(packed.length * Short.BYTES < latencies.length * Float.BYTES);
    }

    @Test
    void namedGroupsOfTheLinePatternAreDiscoverable() {
        // A generic report tool can list the columns without knowing the regex.
        assertEquals(List.of("method", "millis", "path", "status"),
                new ArrayList<>(new TreeMap<>(LINE.namedGroups()).keySet()));
    }
}
