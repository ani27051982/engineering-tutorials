package unit.microservices.apigateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import microservices.apigateway.ApiGateway;
import microservices.apigateway.GatewayRequest;
import microservices.apigateway.GatewayResponse;
import microservices.apigateway.Router;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for ApiGateway.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ApiGatewayTest {

    @Test
    void longestPrefixOnSegmentBoundaries() {
        Router r = new Router().addRoute("/users", "users").addRoute("/users/admin", "admin");
        assertEquals(Optional.of("users"), r.resolve("/users"));
        assertEquals(Optional.of("users"), r.resolve("/users/42"));
        assertEquals(Optional.of("admin"), r.resolve("/users/admin/x"));
        assertEquals(Optional.empty(), r.resolve("/usersx"));
        assertEquals(Optional.empty(), r.resolve("/"));
    }

    @Test
    void rootIsACatchAll() {
        Router r = new Router().addRoute("/", "web").addRoute("/api", "api");
        assertEquals(Optional.of("web"), r.resolve("/anything/at/all"));
        assertEquals(Optional.of("api"), r.resolve("/api/v1"));
    }

    @Test
    void routeOrderDoesNotMatter() {
        Router r = new Router().addRoute("/a/b", "deep").addRoute("/a", "shallow");
        assertEquals(Optional.of("deep"), r.resolve("/a/b/c"));
    }

    @Test
    void malformedRoutesAreRejected() {
        Router r = new Router();
        assertThrows(IllegalArgumentException.class, () -> r.addRoute("users", "x"));
        assertThrows(IllegalArgumentException.class, () -> r.addRoute("/users/", "x"));
        assertThrows(IllegalArgumentException.class, () -> r.addRoute("/users", " "));
    }

    @Test
    void forwardsWithARequestIdAndEchoesIt() {
        List<GatewayRequest> seen = new ArrayList<>();
        ApiGateway gw = new ApiGateway(new Router().addRoute("/users", "users"))
                .register("users", req -> {
                    seen.add(req);
                    return GatewayResponse.of(200, "user list");
                });
        GatewayResponse res = gw.handle(GatewayRequest.get("/users"));
        assertEquals(200, res.status());
        assertEquals("user list", res.body());
        assertEquals("req-1", res.headers().get(ApiGateway.REQUEST_ID_HEADER));
        assertEquals("req-1", seen.get(0).headers().get(ApiGateway.REQUEST_ID_HEADER));
        assertEquals("req-2", gw.handle(GatewayRequest.get("/users")).headers().get(ApiGateway.REQUEST_ID_HEADER));
    }

    @Test
    void keepsAClientSuppliedRequestId() {
        ApiGateway gw = new ApiGateway(new Router().addRoute("/", "web"), () -> "generated")
                .register("web", req -> GatewayResponse.of(200, req.headers().get(ApiGateway.REQUEST_ID_HEADER)));
        GatewayResponse res = gw.handle(new GatewayRequest("GET", "/", Map.of(ApiGateway.REQUEST_ID_HEADER, "abc"), ""));
        assertEquals("abc", res.body());
    }

    @Test
    void errorStatuses() {
        ApiGateway gw = new ApiGateway(new Router().addRoute("/a", "a").addRoute("/b", "b"))
                .register("b", req -> {
                    throw new IllegalStateException("boom");
                });
        assertEquals(404, gw.handle(GatewayRequest.get("/nowhere")).status());
        assertEquals(502, gw.handle(GatewayRequest.get("/a")).status()); // route but no handler
        GatewayResponse crashed = gw.handle(GatewayRequest.get("/b"));
        assertEquals(502, crashed.status());
        assertTrue(!crashed.body().contains("boom"), "internal error text must not leak");
        assertTrue(crashed.headers().containsKey(ApiGateway.REQUEST_ID_HEADER));
    }
}
