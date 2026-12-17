package unit.microservices.bluegreen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import microservices.apigateway.GatewayRequest;
import microservices.apigateway.GatewayResponse;
import microservices.apigateway.ServiceHandler;
import microservices.bluegreen.BlueGreenDeployment;
import microservices.bluegreen.DeploymentException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for BlueGreenDeployment.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BlueGreenDeploymentTest {

    private static ServiceHandler app(String version, boolean healthy) {
        return r -> r.path().equals("/health")
                ? GatewayResponse.of(healthy ? 200 : 503, "health")
                : GatewayResponse.of(200, version);
    }

    private static ServiceHandler app(String version) {
        return app(version, true);
    }

    private static String body(BlueGreenDeployment bg) {
        return bg.handle(GatewayRequest.get("/")).body();
    }

    @Test
    void initialState() {
        BlueGreenDeployment bg = new BlueGreenDeployment("v1", app("v1"));
        assertEquals(List.of("blue", "green", "v1", ""),
                List.of(bg.live(), bg.idle(), bg.versionOf("blue"), bg.versionOf("green")));
        assertEquals("v1", body(bg));
    }

    @Test
    void deployIsInvisibleUntilTheSwitch() {
        BlueGreenDeployment bg = new BlueGreenDeployment("v1", app("v1"));
        assertEquals(BlueGreenDeployment.GREEN, bg.deploy("v2", app("v2")));
        assertEquals("v1", body(bg));
        assertEquals(BlueGreenDeployment.GREEN, bg.switchOver());
        assertEquals("v2", body(bg));
    }

    @Test
    void rollbackIsInstantAndToggles() {
        BlueGreenDeployment bg = new BlueGreenDeployment("v1", app("v1"));
        bg.deploy("v2", app("v2"));
        bg.switchOver();
        assertEquals(BlueGreenDeployment.BLUE, bg.rollback());
        assertEquals("v1", body(bg));
        assertEquals(BlueGreenDeployment.GREEN, bg.rollback());
    }

    @Test
    void unhealthyOrEmptyIdleEnvironmentIsRefused() {
        BlueGreenDeployment bg = new BlueGreenDeployment("v1", app("v1"));
        assertThrows(DeploymentException.class, bg::switchOver);
        bg.deploy("v2", app("v2", false));
        DeploymentException e = assertThrows(DeploymentException.class, bg::switchOver);
        assertTrue(e.getMessage().contains("health check"));
        assertEquals("blue", bg.live());
    }

    @Test
    void crashingHealthCheckCountsAsUnhealthy() {
        BlueGreenDeployment bg = new BlueGreenDeployment("v1", app("v1"));
        bg.deploy("v2", r -> {
            throw new IllegalStateException("not started");
        });
        assertThrows(DeploymentException.class, bg::beginSwitch);
    }

    @Test
    void customHealthPath() {
        List<String> seen = new ArrayList<>();
        ServiceHandler handler = r -> {
            seen.add(r.path());
            return GatewayResponse.of(200, "ok");
        };
        BlueGreenDeployment bg = new BlueGreenDeployment("v1", handler, "/ready");
        bg.deploy("v2", handler);
        bg.switchOver();
        assertEquals(List.of("/ready"), seen);
    }

    @Test
    void switchInProgressGuards() {
        BlueGreenDeployment bg = new BlueGreenDeployment("v1", app("v1"));
        bg.deploy("v2", app("v2"));
        assertEquals("green", bg.beginSwitch());
        assertTrue(bg.isSwitching());
        assertThrows(DeploymentException.class, () -> bg.deploy("v3", app("v3")));
        assertThrows(DeploymentException.class, bg::beginSwitch);
        assertThrows(DeploymentException.class, bg::rollback);
        assertEquals("v1", body(bg)); // still the old side until completeSwitch
        assertEquals("green", bg.completeSwitch());
        assertThrows(DeploymentException.class, bg::completeSwitch);
    }

    @Test
    void abortSwitch() {
        BlueGreenDeployment bg = new BlueGreenDeployment("v1", app("v1"));
        assertThrows(DeploymentException.class, bg::abortSwitch);
        bg.deploy("v2", app("v2"));
        bg.beginSwitch();
        bg.abortSwitch();
        assertFalse(bg.isSwitching());
        assertEquals("blue", bg.live());
    }

    @Test
    void unknownEnvironmentName() {
        assertThrows(DeploymentException.class, () -> new BlueGreenDeployment("v1", app("v1")).versionOf("purple"));
    }
}
