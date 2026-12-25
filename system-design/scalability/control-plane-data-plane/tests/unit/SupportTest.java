package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.controlplane.Secrets;
import com.tutorials.controlplane.metrics.Histogram;
import com.tutorials.controlplane.metrics.PrometheusText;
import com.tutorials.controlplane.settings.SigningKey;
import com.tutorials.controlplane.support.Buckets;
import com.tutorials.controlplane.support.CrashPlan;
import com.tutorials.controlplane.support.Hashing;
import com.tutorials.controlplane.support.Json;
import com.tutorials.controlplane.support.Loop;
import com.tutorials.controlplane.support.SimulatedCrash;
import com.tutorials.controlplane.support.VirtualClock;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * JSON, clocks, buckets, loops, metrics and secrets.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SupportTest {

    @Test
    void jsonIsWrittenAndReadAgain() {
        Map<String, Object> value = Json.map("text", "a \"quote\" \\ and \n a line", "number", -12L, "yes", true, "no",
                false);
        assertEquals("{\"text\":\"a \\\"quote\\\" \\\\ and \\u000a a line\",\"number\":-12,\"yes\":true,\"no\":false}",
                Json.write(value));
        assertEquals(value, Json.parseFlat(Json.write(value)));
        assertEquals("{\"a\":[1,null,{}],\"b\":[]}", Json.write(Json.map("a", Arrays.asList(1, null, Map.of()),
                "b", List.of())));
        assertEquals(Map.of(), Json.parseFlat(" { } "));
        assertEquals(Map.of("a", "\b\f\n\r\t/\\\"A"),
                Json.parseFlat("{\"a\" : \"\\b\\f\\n\\r\\t\\/\\\\\\\"\\u0041\"}"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "[]", "{", "{\"a\"}", "{\"a\":}", "{\"a\":1", "{\"a\":1}x", "{\"a\":1.5}",
        "{\"a\":null}",
        "{\"a\":{}}", "{\"a\":1,}", "{\"a\":1,\"a\":2}", "{\"a\":\"x", "{\"a\":\"\\q\"}", "{\"a\":\"\\u12\"}",
        "{\"a\":\"\\uzzzz\"}", "{\"a\":\"line\nbreak\"}", "{\"a\":99999999999999999999}", "{\"a\":1-2}"})
    void otherJsonIsRefused(String text) {
        assertThrows(IllegalArgumentException.class, () -> Json.parseFlat(text));
    }

    @Test
    void theVirtualClockOnlyMovesForward() {
        VirtualClock clock = new VirtualClock(5);
        clock.advance(7);
        assertEquals(12, clock.nowMs());
        assertThrows(IllegalArgumentException.class, () -> clock.advance(-1));
    }

    @Test
    void aBucketHoldsOneSecondAndRefills() {
        long[] now = {1_000};
        Buckets buckets = new Buckets(() -> now[0]);
        assertEquals(3, taken(buckets, 3));
        now[0] += 500;
        assertEquals(1, taken(buckets, 3), "half a second gives one and a half");
        now[0] -= 60_000;
        assertEquals(0, taken(buckets, 3), "a clock that goes back gives nothing and takes nothing");
        now[0] += 3_600_000;
        assertEquals(5, taken(buckets, 5), "the new limit counts at once, and an hour gives no more than a second");
        assertTrue(buckets.take("somebody else", 1));
    }

    private static int taken(Buckets buckets, int perSecond) {
        int n = 0;
        while (buckets.take("acme", perSecond)) {
            n++;
        }
        return n;
    }

    @Test
    void aCrashPlanCountsSteps() {
        CrashPlan plan = new CrashPlan(2);
        plan.after("one");
        assertEquals("crashed after: two", assertThrows(SimulatedCrash.class, () -> plan.after("two")).getMessage());
        assertEquals(List.of("one", "two"), plan.trace());
    }

    @Test
    void aLoopGoesOnAfterAFailedRoundAndEnds() throws InterruptedException {
        AtomicInteger rounds = new AtomicInteger();
        CountDownLatch five = new CountDownLatch(5);
        List<String> log = new CopyOnWriteArrayList<>();
        Loop loop = new Loop("test", () -> 1, () -> {
            five.countDown();
            if (rounds.incrementAndGet() == 2) {
                throw new IllegalStateException("bad luck");
            }
        }, log::add);
        assertTrue(five.await(30, TimeUnit.SECONDS));
        loop.close();
        int after = rounds.get();
        assertEquals(1, log.size());
        assertTrue(log.getFirst().contains("bad luck"));
        loop.close();
        assertEquals(after, rounds.get(), "nothing happens after close");
    }

    @Test
    void anInterruptedLoopEndsAndAnInterruptedCloseRemembersIt() throws InterruptedException {
        List<Thread> threads = new CopyOnWriteArrayList<>();
        Loop loop = new Loop("test", () -> threads.isEmpty() ? 0 : 3_600_000, () -> threads.add(Thread.currentThread()),
                line -> { });
        while (threads.isEmpty()) {
            Thread.onSpinWait();
        }
        threads.getFirst().interrupt();
        threads.getFirst().join(30_000);
        assertFalse(threads.getFirst().isAlive());

        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        Loop busy = new Loop("busy", () -> 0, () -> {
            inside.countDown();
            try {
                goOn.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }, line -> { });
        inside.await();
        Thread.currentThread().interrupt();
        busy.close();
        assertTrue(Thread.interrupted(), "the caller still learns about its interrupt");
        goOn.countDown();
        busy.close();
        loop.close();
    }

    @Test
    void metricsHaveTheFormatOfPrometheus() {
        Histogram h = new Histogram();
        h.add(0.001);
        h.add(0.02);
        h.add(60);
        String text = new PrometheusText().metric("m", "gauge", "Help.").value("m", "", 2).value("m", "a=\"b\"", 0.25)
                .values("n", "", "Status", Map.of(200, 3L)).values("n", "x=\"y\"", "s", Map.of("OK", 1L))
                .histogram("h", "x=\"y\"", h).text();
        assertTrue(text.startsWith("# HELP m Help.\n# TYPE m gauge\nm 2\nm{a=\"b\"} 0.25\nn{Status=\"200\"} 3\n"
                + "n{x=\"y\",s=\"ok\"} 1\nh_bucket{x=\"y\",le=\"0.001\"} 1\n"), text);
        assertTrue(text.contains("h_bucket{x=\"y\",le=\"0.025\"} 2\n"), text);
        assertTrue(text.endsWith("h_bucket{x=\"y\",le=\"+Inf\"} 3\nh_sum{x=\"y\"} 60.021\nh_count{x=\"y\"} 3\n"), text);
    }

    @Test
    void secretsComeFromTheEnvironmentOrAreRandom() {
        String shared = Base64.getEncoder().encodeToString(new byte[32]);
        String pair = SigningKey.generate().toText();
        Secrets given = Secrets.from(Map.of("SETTINGS_SIGNING_KEY", pair, "STOP_LIST_SIGNING_KEY", pair,
                "ADMIN_LOGIN_KEY", shared, "STOP_LIST_LOGIN_KEY", shared, "HOP_KEYS", shared + "," + shared));
        assertEquals(pair, given.settings().toText());
        assertArrayEquals(new byte[32], given.admin());
        assertEquals(2, given.hop().size());
        Secrets random = Secrets.from(Map.of());
        assertFalse(Arrays.equals(random.admin(), Secrets.from(Map.of()).admin()));
        assertEquals(32, random.hop().getFirst().length);
        assertThrows(IllegalArgumentException.class, () -> Secrets.from(Map.of("ADMIN_LOGIN_KEY", "c2hvcnQ=")));
        assertThrows(IllegalStateException.class, () -> SigningKey.parse(shared + ":" + shared));
        assertEquals(43, Secrets.randomText().length());
    }

    @Test
    void hashesAreTheKnownOnes() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Hashing.sha256Hex("abc"));
        assertEquals(32, Hashing.hmac(new byte[] {1}, "x").length);
        assertThrows(IllegalStateException.class, () -> Hashing.sure(() -> {
            throw new NoSuchAlgorithmException("none");
        }));
    }
}
