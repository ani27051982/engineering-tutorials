package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import microservices.apigateway.ApiGateway;
import microservices.apigateway.GatewayRequest;
import microservices.apigateway.GatewayResponse;
import microservices.apigateway.ServiceHandler;
import microservices.bluegreen.BlueGreenDeployment;
import microservices.bluegreen.DeploymentException;
import microservices.canary.CanaryRelease;
import microservices.canary.CanaryState;
import microservices.canary.StableHash;
import microservices.featureflags.EvaluationContext;
import microservices.featureflags.FeatureFlags;
import microservices.featureflags.FlagDefinition;
import microservices.featureflags.Reason;
import microservices.sidecar.RouteMetrics;
import microservices.sidecar.Sidecar;
import microservices.sidecar.SidecarConfig;
import microservices.stranglerfig.StranglerRouter;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Named bugs of the deployment patterns. Each test name says which bug it
 * guards against.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class DeploymentBugRegressionTest {

    private static GatewayResponse ok(String body) {
        return GatewayResponse.of(200, body);
    }

    @Test
    void sidecarMustNotRetryAPost() {
        // Bug: retrying every failed request repeats non-idempotent writes (two orders).
        List<String> calls = new ArrayList<>();
        new Sidecar(r -> {
            calls.add(r.method());
            return GatewayResponse.of(503, "busy");
        }, new SidecarConfig("t", true)).handle(new GatewayRequest("POST", "/orders", Map.of(), ""));
        assertEquals(List.of("POST"), calls);
    }

    @Test
    void sidecarCountsARetriedRequestOnceInMetrics() {
        // Bug: counting attempts instead of requests inflates traffic and error rates.
        Iterator<Integer> statuses = List.of(500, 200).iterator();
        Sidecar sidecar = new Sidecar(r -> GatewayResponse.of(statuses.next(), ""), new SidecarConfig("t", true));
        sidecar.handle(GatewayRequest.get("/orders"));
        assertEquals(List.of(new RouteMetrics("GET /orders", 1, 0)), sidecar.metrics());
    }

    @Test
    void sidecarLowercaseClientRequestIdIsKeptNotDuplicated() {
        // Bug: a case-sensitive lookup ignores "x-request-id" and forwards two id headers.
        List<Map<String, String>> seen = new ArrayList<>();
        new Sidecar(r -> {
            seen.add(r.headers());
            return ok("");
        }, new SidecarConfig("", true)).handle(new GatewayRequest("GET", "/", Map.of("x-request-id", "trace-1"), ""));
        assertEquals(Map.of(ApiGateway.REQUEST_ID_HEADER, "trace-1"), seen.get(0));
    }

    @Test
    void stranglerShadowMustNotDuplicateWrites() {
        // Bug: shadowing a POST makes the modern service perform the write a second time.
        List<String> modernCalls = new ArrayList<>();
        StranglerRouter router = new StranglerRouter(r -> ok(""), r -> {
            modernCalls.add(r.method());
            return ok("");
        });
        router.shadow("/orders");
        router.handle(new GatewayRequest("POST", "/orders", Map.of(), ""));
        assertEquals(List.of(), modernCalls);
    }

    @Test
    void stranglerPrefixMustNotMatchInsideAPathSegment() {
        // Bug: a bare startsWith("/orders") migrates "/ordersx" by accident.
        StranglerRouter router = new StranglerRouter(r -> ok(""), r -> ok(""));
        router.migrate("/orders");
        assertEquals(StranglerRouter.LEGACY, router.route("/ordersx"));
    }

    @Test
    void stranglerShadowCrashMustNotReachTheUser() {
        // Bug: letting the modern service's exception escape breaks a route that legacy serves fine.
        StranglerRouter router = new StranglerRouter(r -> ok("legacy"), r -> {
            throw new IllegalStateException("modern down");
        });
        router.shadow("/search");
        assertEquals("legacy", router.handle(GatewayRequest.get("/search")).body());
        assertEquals(List.of("GET /search legacy=200:legacy modern=error"), router.mismatches());
    }

    @Test
    void blueGreenDeployAfterSwitchMustClearTheRollbackTarget() {
        // Bug: rolling back onto an environment that was redeployed serves an untested version.
        BlueGreenDeployment bg = new BlueGreenDeployment("v1", r -> ok("v1"));
        bg.deploy("v2", r -> ok("v2"));
        bg.switchOver();
        bg.deploy("v3-broken", r -> GatewayResponse.of(500, "v3"));
        assertThrows(DeploymentException.class, bg::rollback);
        assertEquals("v2", bg.handle(GatewayRequest.get("/")).body());
    }

    @Test
    void blueGreenFailedHealthCheckMustNotLeaveASwitchInProgress() {
        // Bug: setting the in-progress flag before the health check blocks every later deploy.
        BlueGreenDeployment bg = new BlueGreenDeployment("v1", r -> ok(""));
        bg.deploy("v2", r -> GatewayResponse.of(503, "starting"));
        assertThrows(DeploymentException.class, bg::beginSwitch);
        assertFalse(bg.isSwitching());
        assertEquals("green", bg.deploy("v2.1", r -> ok("")));
    }

    @Test
    void canaryRateExactlyAtTheThresholdMustNotRollBack() {
        // Bug: using >= instead of > rolls back a canary that is exactly within budget.
        CanaryRelease release = new CanaryRelease(r -> ok(""), r -> ok(""), 100, 10);
        release.promote();
        for (int i = 0; i < 10; i++) {
            release.record(CanaryRelease.CANARY, i != 0); // 1 error in 10 = exactly 100 per mille
        }
        assertEquals(CanaryState.RUNNING, release.state());
    }

    @Test
    void canaryHashMustBeUnsignedAndUseUtf8Bytes() {
        // Bug: a signed int hash gives negative buckets; hashing chars instead of UTF-8 bytes
        // (or forgetting "& 0xFF" on Java's signed bytes) disagrees with every other language.
        assertEquals(4115888500L, StableHash.fnv1a32("user-1")); // above Integer.MAX_VALUE
        assertEquals(0, StableHash.stableBucket("user-1"));
        assertEquals(1125401212L, StableHash.fnv1a32("zoë"));
        assertEquals(21, StableHash.stableBucket("日本"));
    }

    @Test
    void canaryStageMetricsResetOnPromote() {
        // Bug: carrying errors from 1 % into 5 % rolls back a fixed canary for old failures.
        CanaryRelease release = new CanaryRelease(r -> ok(""), r -> ok(""), 500, 2);
        release.promote();
        release.record(CanaryRelease.CANARY, false);
        release.promote();
        release.record(CanaryRelease.CANARY, true);
        release.record(CanaryRelease.CANARY, true);
        assertEquals(CanaryState.RUNNING, release.state());
        assertEquals(0, release.stageMetrics().errors());
    }

    @Test
    void flagsRolloutBucketIncludesTheFlagName() {
        // Bug: bucketing by user id alone gives every 30 % flag the very same 30 % of users.
        FeatureFlags flags = new FeatureFlags();
        flags.define(FlagDefinition.named("new-checkout").withRolloutPercent(30));
        flags.define(FlagDefinition.named("dark-mode").withRolloutPercent(30));
        List<Boolean> a = IntStream.rangeClosed(1, 12)
                .mapToObj(i -> flags.isEnabled("new-checkout", EvaluationContext.of("user-" + i))).toList();
        List<Boolean> b = IntStream.rangeClosed(1, 12)
                .mapToObj(i -> flags.isEnabled("dark-mode", EvaluationContext.of("user-" + i))).toList();
        assertNotEquals(a, b);
    }

    @Test
    void flagsAnonymousUserIsNeverInARolloutOrList() {
        // Bug: an empty user id hashes to one fixed bucket, so all anonymous traffic flips together.
        FeatureFlags flags = new FeatureFlags();
        flags.define(FlagDefinition.named("search").withAllowlist("").withRolloutPercent(100));
        assertEquals(Reason.DEFAULT, flags.evaluate("search", EvaluationContext.of(""), true).reason());
        assertTrue(flags.isEnabled("search", EvaluationContext.of("someone")));
    }

    @Test
    void trafficKeepsFlowingWhileTheIdleSideAnswersItsHealthCheck() {
        // Bug: beginSwitch ran the health check inside the lock that handle() needs, so a slow new
        // version stopped all traffic to the healthy old one.
        BlueGreenDeployment bg = new BlueGreenDeployment("v1", r -> GatewayResponse.of(200, "v1"));
        List<String> servedDuringTheCheck = new ArrayList<>();
        ServiceHandler v2 = r -> {
            try {
                servedDuringTheCheck.add(CompletableFuture.supplyAsync(() -> bg.handle(GatewayRequest.get("/")).body())
                        .get(5, TimeUnit.SECONDS));
            } catch (Exception e) {
                servedDuringTheCheck.add("blocked: " + e);
            }
            // The switch is only reserved: nobody can complete it before the check has passed.
            assertThrows(DeploymentException.class, bg::completeSwitch);
            assertThrows(DeploymentException.class, bg::abortSwitch);
            return GatewayResponse.of(200, "ok");
        };
        bg.deploy("v2", v2);
        assertEquals("green", bg.beginSwitch());
        assertEquals(List.of("v1"), servedDuringTheCheck);
        bg.abortSwitch();
        assertEquals("green", bg.switchOver());
        assertEquals(List.of("v1", "v1"), servedDuringTheCheck);
    }
}
