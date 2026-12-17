package unit.microservices.sidecar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import microservices.apigateway.ApiGateway;
import microservices.apigateway.GatewayRequest;
import microservices.apigateway.GatewayResponse;
import microservices.apigateway.ServiceHandler;
import microservices.sidecar.RouteMetrics;
import microservices.sidecar.Sidecar;
import microservices.sidecar.SidecarConfig;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for Sidecar.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SidecarTest {

    /** The application: business logic only. Answers the queued statuses, then 200. */
    private final List<GatewayRequest> seen = new ArrayList<>();
    private final List<Integer> statuses = new ArrayList<>();
    private final ServiceHandler app = request -> {
        seen.add(request);
        int status = statuses.isEmpty() ? 200 : statuses.remove(0);
        return GatewayResponse.of(status, "orders for " + request.path());
    };

    private static GatewayRequest request(String method, String path, Map<String, String> headers) {
        return new GatewayRequest(method, path, headers, "");
    }

    @Test
    void addsBearerTokenAndRequestId() {
        GatewayResponse response = new Sidecar(app, new SidecarConfig("s3cret", true)).handle(GatewayRequest.get("/orders"));
        assertEquals(Map.of(ApiGateway.REQUEST_ID_HEADER, "req-1", Sidecar.AUTHORIZATION_HEADER, "Bearer s3cret"),
                seen.get(0).headers());
        assertEquals("req-1", response.headers().get(ApiGateway.REQUEST_ID_HEADER));
    }

    @Test
    void platformTokenReplacesAClientAuthorizationHeader() {
        new Sidecar(app, new SidecarConfig("platform", true))
                .handle(request("GET", "/", Map.of("authorization", "Bearer forged")));
        assertEquals("Bearer platform", seen.get(0).headers().get(Sidecar.AUTHORIZATION_HEADER));
        assertFalse(seen.get(0).headers().containsKey("authorization"));
    }

    @Test
    void emptyTokenPassesHeadersThrough() {
        new Sidecar(app, new SidecarConfig("", true)).handle(request("GET", "/", Map.of("Authorization", "Bearer user")));
        assertEquals("Bearer user", seen.get(0).headers().get("Authorization"));
    }

    @Test
    void injectedIdsAndClientIds() {
        Iterator<String> ids = List.of("a", "b").iterator();
        Sidecar sidecar = new Sidecar(app, new SidecarConfig("", true), ids::next);
        assertEquals("a", sidecar.handle(GatewayRequest.get("/")).headers().get(ApiGateway.REQUEST_ID_HEADER));
        assertEquals("client", sidecar.handle(request("GET", "/", Map.of("x-request-id", "client")))
                .headers().get(ApiGateway.REQUEST_ID_HEADER));
        assertEquals("b", sidecar.handle(GatewayRequest.get("/")).headers().get(ApiGateway.REQUEST_ID_HEADER));
    }

    @Test
    void getIsRetriedOnceThenGivesUp() {
        statuses.addAll(List.of(500, 503, 200));
        assertEquals(503, new Sidecar(app, new SidecarConfig("", true)).handle(GatewayRequest.get("/")).status());
        assertEquals(2, seen.size());
    }

    @Test
    void retryCanBeSwitchedOff() {
        statuses.addAll(List.of(500, 200));
        assertEquals(500, new Sidecar(app, new SidecarConfig("", false)).handle(GatewayRequest.get("/")).status());
        assertEquals(1, seen.size());
    }

    @Test
    void aCrashingAppBecomes502AndAGetIsRetried() {
        int[] calls = {0};
        Sidecar sidecar = new Sidecar(request -> {
            calls[0]++;
            throw new IllegalStateException("db down");
        }, new SidecarConfig("", true));
        GatewayResponse response = sidecar.handle(GatewayRequest.get("/orders"));
        assertEquals(502, response.status());
        assertEquals("app error: db down", response.body());
        assertEquals(2, calls[0]);
        assertEquals(List.of(new RouteMetrics("GET /orders", 1, 1)), sidecar.metrics());
    }

    @Test
    void metricsAndLogPerRoute() {
        statuses.addAll(List.of(200, 500, 201));
        Sidecar sidecar = new Sidecar(app, new SidecarConfig("", false));
        sidecar.handle(GatewayRequest.get("/b"));
        sidecar.handle(GatewayRequest.get("/a"));
        sidecar.handle(request("POST", "/a", Map.of()));
        assertEquals(List.of(new RouteMetrics("GET /a", 1, 1), new RouteMetrics("GET /b", 1, 0),
                new RouteMetrics("POST /a", 1, 0)), sidecar.metrics());
        assertEquals(List.of("req-1 GET /b -> 200 attempts=1", "req-2 GET /a -> 500 attempts=1",
                "req-3 POST /a -> 201 attempts=1"), sidecar.log());
    }

    @Test
    void reconfigureChangesConcernsNotTheApp() {
        Sidecar sidecar = new Sidecar(app, new SidecarConfig("old", true));
        sidecar.handle(GatewayRequest.get("/"));
        sidecar.reconfigure(new SidecarConfig("new", true));
        sidecar.handle(GatewayRequest.get("/"));
        assertEquals(List.of("Bearer old", "Bearer new"),
                seen.stream().map(r -> r.headers().get(Sidecar.AUTHORIZATION_HEADER)).toList());
        assertEquals(new SidecarConfig("new", true), sidecar.config());
    }
}
