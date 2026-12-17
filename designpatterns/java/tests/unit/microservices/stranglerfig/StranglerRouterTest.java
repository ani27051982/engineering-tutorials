package unit.microservices.stranglerfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import microservices.apigateway.GatewayRequest;
import microservices.apigateway.GatewayResponse;
import microservices.apigateway.ServiceHandler;
import microservices.stranglerfig.StranglerException;
import microservices.stranglerfig.StranglerRouter;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Unit tests for StranglerRouter.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class StranglerRouterTest {

    private final ServiceHandler legacy = r -> GatewayResponse.of(200, "legacy " + r.path());
    private final ServiceHandler modern = r -> GatewayResponse.of(200, "modern " + r.path());
    private final StranglerRouter router = new StranglerRouter(legacy, modern);

    @Test
    void everythingIsLegacyAtFirst() {
        assertEquals(StranglerRouter.LEGACY, router.route("/orders/1"));
        assertEquals("legacy /orders/1", router.handle(GatewayRequest.get("/orders/1")).body());
        assertEquals(List.of(), router.routes());
    }

    @Test
    void migrateSendsThePrefixAndItsSubpathsToModern() {
        router.migrate("/orders");
        assertEquals(List.of("modern", "modern", "legacy", "legacy"), List.of(router.route("/orders"),
                router.route("/orders/1"), router.route("/ordersx"), router.route("/users")));
        assertEquals("modern /orders",
                router.handle(new GatewayRequest("POST", "/orders", Map.of(), "")).body());
    }

    @Test
    void rollbackReturnsTheRouteToLegacy() {
        router.migrate("/orders");
        router.rollback("/orders");
        assertEquals(StranglerRouter.LEGACY, router.route("/orders/1"));
        assertThrows(StranglerException.class, () -> router.rollback("/orders"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"orders", "/orders/", ""})
    void invalidPrefixes(String prefix) {
        assertThrows(StranglerException.class, () -> router.migrate(prefix));
        assertThrows(StranglerException.class, () -> router.shadow(prefix));
    }

    @Test
    void stateErrors() {
        router.migrate("/a");
        assertThrows(StranglerException.class, () -> router.migrate("/a"));
        assertThrows(StranglerException.class, () -> router.shadow("/a"));
        router.shadow("/b");
        assertThrows(StranglerException.class, () -> router.shadow("/b"));
    }

    @Test
    void shadowAnswersFromLegacyAndLogsDifferences() {
        router.shadow("/search");
        assertEquals("legacy /search", router.handle(GatewayRequest.get("/search")).body());
        assertEquals(List.of("GET /search legacy=200:legacy /search modern=200:modern /search"), router.mismatches());
        assertEquals(List.of("/search=shadow"), router.routes());
    }

    @Test
    void identicalShadowAnswersAreNotLogged() {
        StranglerRouter same = new StranglerRouter(legacy, legacy);
        same.shadow("/");
        same.handle(GatewayRequest.get("/x"));
        assertEquals(List.of(), same.mismatches());
    }

    @Test
    void rootPrefixCompletesTheMigration() {
        router.migrate("/");
        assertEquals(StranglerRouter.MODERN, router.route("/anything"));
    }

    @Test
    void legacyErrorsPropagate() {
        StranglerRouter broken = new StranglerRouter(r -> {
            throw new IllegalStateException("monolith down");
        }, modern);
        assertThrows(IllegalStateException.class, () -> broken.handle(GatewayRequest.get("/")));
    }
}
