package unit.microservices.canary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import microservices.apigateway.GatewayRequest;
import microservices.apigateway.GatewayResponse;
import microservices.canary.CanaryException;
import microservices.canary.CanaryRelease;
import microservices.canary.CanaryState;
import microservices.canary.StableHash;
import microservices.canary.VersionMetrics;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for CanaryRelease.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CanaryReleaseTest {

    private static final List<String> USERS = IntStream.rangeClosed(1, 200).mapToObj(i -> "user-" + i).toList();

    private static CanaryRelease release(int threshold, int minRequests, int canaryStatus) {
        return new CanaryRelease(r -> GatewayResponse.of(200, "stable"), r -> GatewayResponse.of(canaryStatus, "canary"),
                threshold, minRequests);
    }

    @Test
    void fnv1a32KnownVectors() {
        assertEquals(0x811C9DC5L, StableHash.fnv1a32(""));
        assertEquals(0xE40C292CL, StableHash.fnv1a32("a"));
        assertEquals(0xBF9CF968L, StableHash.fnv1a32("foobar"));
    }

    @Test
    void bucketsAreInRangeAndStable() {
        for (String u : USERS) {
            int b = StableHash.stableBucket(u);
            assertTrue(b >= 0 && b < 100);
            assertEquals(b, StableHash.stableBucket(u));
        }
    }

    @Test
    void promotionWalksTheStages() {
        CanaryRelease r = release(50, 1, 200);
        assertEquals(CanaryState.PENDING, r.state());
        assertEquals(0, r.percent());
        List<Integer> seen = new ArrayList<>();
        for (int i = 0; i < CanaryRelease.STAGES.size(); i++) {
            seen.add(r.promote());
        }
        assertEquals(CanaryRelease.STAGES, seen);
        assertEquals(CanaryState.COMPLETE, r.state());
        assertThrows(CanaryException.class, r::promote);
    }

    @Test
    void canaryGroupOnlyGrows() {
        CanaryRelease r = release(50, 1, 200);
        Set<String> previous = new HashSet<>();
        for (int i = 0; i < CanaryRelease.STAGES.size(); i++) {
            r.promote();
            Set<String> current = new HashSet<>();
            USERS.stream().filter(u -> r.route(u).equals(CanaryRelease.CANARY)).forEach(current::add);
            assertTrue(current.containsAll(previous));
            previous = current;
        }
        assertEquals(USERS.size(), previous.size());
    }

    @Test
    void automaticRollbackWhenErrorRateExceedsThreshold() {
        CanaryRelease r = release(200, 5, 200);
        r.promote();
        for (boolean ok : new boolean[] {true, true, false, false}) {
            r.record(CanaryRelease.CANARY, ok);
        }
        assertEquals(CanaryState.RUNNING, r.state()); // 4 < minRequests
        r.record(CanaryRelease.CANARY, true); // 2 / 5 = 400 per mille > 200
        assertEquals(CanaryState.ROLLED_BACK, r.state());
        assertEquals(0, r.percent());
        assertTrue(USERS.stream().allMatch(u -> r.route(u).equals(CanaryRelease.STABLE)));
    }

    @Test
    void manualRollbackAndTerminalState() {
        CanaryRelease r = release(50, 1, 200);
        r.promote();
        r.rollback();
        assertThrows(CanaryException.class, r::rollback);
        assertThrows(CanaryException.class, r::promote);
    }

    @Test
    void serveRoutesRecordsAndRollsBack() {
        CanaryRelease r = release(0, 1, 500);
        for (int i = 0; i < 4; i++) {
            r.promote();
        }
        String canaryUser = USERS.stream().filter(u -> r.route(u).equals(CanaryRelease.CANARY)).findFirst().orElseThrow();
        assertEquals(500, r.serve(canaryUser, GatewayRequest.get("/")).status());
        assertEquals(CanaryState.ROLLED_BACK, r.state());
        assertEquals("stable", r.serve(canaryUser, GatewayRequest.get("/")).body());
        assertEquals(new VersionMetrics(1, 1), r.metrics(CanaryRelease.CANARY));
        assertEquals(new VersionMetrics(1, 0), r.metrics(CanaryRelease.STABLE));
    }

    @Test
    void aCrashingCanaryCountsAsAnError() {
        CanaryRelease r = new CanaryRelease(req -> GatewayResponse.of(200, "stable"), req -> {
            throw new IllegalStateException("boom");
        }, 1000);
        for (int i = 0; i < 5; i++) {
            r.promote();
        }
        assertEquals(502, r.serve("anyone", GatewayRequest.get("/")).status());
        assertEquals(new VersionMetrics(1, 1), r.metrics(CanaryRelease.CANARY));
    }

    @Test
    void invalidSettingsAndUnknownVersions() {
        assertThrows(CanaryException.class, () -> release(-1, 1, 200));
        assertThrows(CanaryException.class, () -> release(1001, 1, 200));
        assertThrows(CanaryException.class, () -> release(50, 0, 200));
        CanaryRelease r = release(50, 1, 200);
        assertThrows(CanaryException.class, () -> r.record("beta", true));
        assertThrows(CanaryException.class, () -> r.metrics("beta"));
    }
}
