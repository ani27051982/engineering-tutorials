package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import microservices.apigateway.GatewayRequest;
import microservices.apigateway.GatewayResponse;
import microservices.apigateway.ServiceHandler;
import microservices.bluegreen.BlueGreenDeployment;
import microservices.canary.CanaryRelease;
import microservices.canary.CanaryState;
import microservices.featureflags.EvaluationContext;
import microservices.featureflags.FeatureFlags;
import microservices.featureflags.FlagDefinition;
import microservices.sidecar.RouteMetrics;
import microservices.sidecar.Sidecar;
import microservices.sidecar.SidecarConfig;
import microservices.stranglerfig.StranglerRouter;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * One release of the orders service through all five deployment patterns.
 *
 * <ol>
 *   <li>Strangler fig: {@code /orders} is shadowed (no mismatches), then migrated to the new service.</li>
 *   <li>Sidecar: the new service is only reached through its sidecar (token, ids, GET retry, metrics).</li>
 *   <li>Blue/green: orders v1 runs on blue.</li>
 *   <li>Feature flags: v2 ships "express shipping" dark behind a flag.</li>
 *   <li>Canary: a broken v2.0 rolls itself back on its first error (the sidecar's retry then lands
 *       on stable, so the user never sees it); the fixed v2.1 is promoted to 100 %.</li>
 *   <li>Blue/green cut-over to v2.1, flag opened and killed, then an instant rollback to v1.</li>
 * </ol>
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ReleasePipelineTest {

    private static final String USER_HEADER = "X-User-Id";
    private static final List<String> USERS = IntStream.rangeClosed(1, 40).mapToObj(i -> "user-" + i).toList();

    private static GatewayResponse monolith(GatewayRequest request) {
        return GatewayResponse.of(200, "order page " + request.path());
    }

    /** A version of the new orders service; it knows nothing about tokens, retries or metrics. */
    private static ServiceHandler ordersService(FeatureFlags flags, boolean broken) {
        return request -> {
            if (request.path().equals("/health")) {
                return GatewayResponse.of(200, "ok");
            }
            assertEquals("Bearer orders-token", request.headers().get(Sidecar.AUTHORIZATION_HEADER));
            if (broken) {
                return GatewayResponse.of(500, "crashed");
            }
            String user = request.headers().getOrDefault(USER_HEADER, "");
            boolean express = flags != null && flags.isEnabled("express-shipping", EvaluationContext.of(user));
            return GatewayResponse.of(200, "order page " + request.path() + (express ? " +express" : ""));
        };
    }

    private static GatewayResponse get(StranglerRouter router, String user, String path) {
        return router.handle(new GatewayRequest("GET", path, Map.of(USER_HEADER, user), ""));
    }

    private static String userOf(GatewayRequest request) {
        return request.headers().getOrDefault(USER_HEADER, "");
    }

    @Test
    void releasePipeline() {
        FeatureFlags flags = new FeatureFlags();
        flags.define(FlagDefinition.named("express-shipping").withAllowlist("user-1"));
        BlueGreenDeployment deployment = new BlueGreenDeployment("v1", ordersService(null, false));

        // What the sidecar fronts is swapped (blue/green, canary, blue/green) without it noticing.
        AtomicReference<ServiceHandler> entry = new AtomicReference<>(deployment);
        Sidecar sidecar = new Sidecar(request -> entry.get().handle(request), new SidecarConfig("orders-token", true));
        StranglerRouter router = new StranglerRouter(ReleasePipelineTest::monolith, sidecar);
        int modernRequests = 0;

        // 1. Strangle /orders in: shadow first, then migrate.
        router.shadow("/orders");
        assertEquals("order page /orders/42", get(router, "user-5", "/orders/42").body());
        modernRequests++;
        assertEquals(List.of(), router.mismatches());
        router.migrate("/orders");
        assertEquals(StranglerRouter.MODERN, router.route("/orders/42"));
        assertEquals(StranglerRouter.LEGACY, router.route("/users/1"));

        // 2. A broken v2.0 as a canary: the first canary error rolls it back.
        CanaryRelease broken = new CanaryRelease(deployment, ordersService(flags, true), 100);
        entry.set(request -> broken.serve(userOf(request), request));
        assertEquals(1, broken.promote());
        String canaryUser = USERS.stream().filter(u -> broken.route(u).equals(CanaryRelease.CANARY)).findFirst()
                .orElseThrow();
        GatewayResponse response = get(router, canaryUser, "/orders/42");
        modernRequests++;
        // The sidecar retried the GET; by then the canary had rolled itself back.
        assertEquals(200, response.status());
        assertEquals(CanaryState.ROLLED_BACK, broken.state());
        assertEquals(1, broken.metrics(CanaryRelease.CANARY).errors());
        assertEquals(1, broken.metrics(CanaryRelease.STABLE).requests());

        // 3. The fixed v2.1 goes through every stage with healthy traffic.
        CanaryRelease canary = new CanaryRelease(deployment, ordersService(flags, false), 100, 5);
        entry.set(request -> canary.serve(userOf(request), request));
        Set<String> seenExpress = new HashSet<>();
        while (canary.state() != CanaryState.COMPLETE) {
            canary.promote();
            for (String user : USERS) {
                response = get(router, user, "/orders/42");
                modernRequests++;
                assertEquals(200, response.status());
                if (response.body().endsWith("+express")) {
                    seenExpress.add(user);
                }
            }
        }
        assertEquals(Set.of("user-1"), seenExpress); // shipped dark: only the allowlisted tester
        assertEquals(0, canary.metrics(CanaryRelease.CANARY).errors());

        // 4. Blue/green cut-over to v2.1 and retire the canary.
        assertEquals("green", deployment.deploy("v2.1", ordersService(flags, false)));
        assertEquals("green", deployment.switchOver());
        entry.set(deployment);
        flags.setRollout("express-shipping", 100);
        assertTrue(get(router, "user-7", "/orders/42").body().endsWith("+express"));
        flags.kill("express-shipping");
        assertFalse(get(router, "user-1", "/orders/42").body().endsWith("+express"));
        modernRequests += 2;

        // 5. Instant rollback to v1 on blue.
        deployment.rollback();
        flags.enable("express-shipping");
        assertEquals("order page /orders/42", get(router, "user-1", "/orders/42").body());
        modernRequests++;

        // The sidecar saw every request to the new service, and no error survived.
        assertEquals(List.of(new RouteMetrics("GET /orders/42", modernRequests, 0)), sidecar.metrics());
        assertEquals("order page /users/1", get(router, "user-1", "/users/1").body()); // never migrated
        assertEquals(modernRequests, sidecar.metrics().get(0).count());
    }
}
