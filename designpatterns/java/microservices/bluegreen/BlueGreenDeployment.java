package microservices.bluegreen;

import java.util.Map;
import java.util.function.Function;
import microservices.apigateway.GatewayRequest;
import microservices.apigateway.GatewayResponse;
import microservices.apigateway.ServiceHandler;

/**
 * Two identical environments, one live, and an atomic switch between them: Blue/Green deployment.
 *
 * <p>A release deploys to the idle environment (users see nothing), {@link #beginSwitch()}
 * health-checks it and refuses an unhealthy one, and {@link #completeSwitch()} flips the live
 * pointer in one assignment. The old version keeps running on the other side, so
 * {@link #rollback()} is instant and needs no health check. While a switch is in progress,
 * deploying or starting another switch is an error and traffic stays on the old side.
 *
 * <p>Thread safety: all state is guarded by one lock, so the flip is atomic for concurrent
 * callers. The handlers run outside it, for requests and for the health check: a slow new version
 * must not block traffic to the old one.
 *
 * @author Animesh Kumar Dubey
 */
public final class BlueGreenDeployment implements ServiceHandler {

    /** The environment that starts live. */
    public static final String BLUE = "blue";
    /** The environment that starts empty. */
    public static final String GREEN = "green";

    private record Deployment(String version, ServiceHandler handler) {
    }

    private final Map<String, Deployment[]> envs = Map.of(BLUE, new Deployment[1], GREEN, new Deployment[1]);
    private final String healthPath;
    private String live = BLUE;
    private String rollbackTarget;
    private boolean switching;
    private boolean verified; // the reserved switch has passed its health check

    /**
     * Blue live with the initial version, green empty, health checks on {@code /health}.
     *
     * @param initialVersion version running on blue
     * @param initialHandler its handler
     */
    public BlueGreenDeployment(String initialVersion, ServiceHandler initialHandler) {
        this(initialVersion, initialHandler, "/health");
    }

    /**
     * Blue live with the initial version, green empty.
     *
     * @param initialVersion version running on blue
     * @param initialHandler its handler
     * @param healthPath path whose GET must answer 200 before a switch
     */
    public BlueGreenDeployment(String initialVersion, ServiceHandler initialHandler, String healthPath) {
        envs.get(BLUE)[0] = new Deployment(initialVersion, initialHandler);
        this.healthPath = healthPath;
    }

    private static String other(String env) {
        return env.equals(BLUE) ? GREEN : BLUE;
    }

    /**
     * The environment taking traffic.
     *
     * @return {@link #BLUE} or {@link #GREEN}
     */
    public synchronized String live() {
        return live;
    }

    /**
     * The other environment.
     *
     * @return {@link #BLUE} or {@link #GREEN}
     */
    public synchronized String idle() {
        return other(live);
    }

    /**
     * The version deployed to an environment.
     *
     * @param env {@link #BLUE} or {@link #GREEN}
     * @return the version, or {@code ""} when empty
     * @throws DeploymentException for an unknown environment name
     */
    public synchronized String versionOf(String env) {
        Deployment[] slot = envs.get(env);
        if (slot == null) {
            throw new DeploymentException("unknown environment " + env);
        }
        return slot[0] == null ? "" : slot[0].version();
    }

    /**
     * Whether a switch has begun and not yet completed or been aborted.
     *
     * @return true while switching
     */
    public synchronized boolean isSwitching() {
        return switching;
    }

    /**
     * Installs a version on the idle environment. This overwrites the rollback target.
     *
     * @param version version label
     * @param handler its handler
     * @return the idle environment's name
     * @throws DeploymentException while a switch is in progress
     */
    public synchronized String deploy(String version, ServiceHandler handler) {
        if (switching) {
            throw new DeploymentException("a switch is in progress");
        }
        String target = idle();
        envs.get(target)[0] = new Deployment(version, handler);
        // The idle side was the rollback target; it now runs something else.
        rollbackTarget = null;
        return target;
    }

    private boolean healthy(Deployment deployment) {
        try {
            return deployment.handler().handle(GatewayRequest.get(healthPath)).status() == 200;
        } catch (RuntimeException e) {
            return false; // a crashing health check means unhealthy
        }
    }

    /**
     * Health-checks the idle environment and reserves the switch.
     *
     * @return the target environment's name
     * @throws DeploymentException if switching already, the idle side is empty or unhealthy
     */
    public String beginSwitch() {
        String target;
        Deployment deployment;
        synchronized (this) {
            if (switching) {
                throw new DeploymentException("a switch is already in progress");
            }
            target = idle();
            deployment = envs.get(target)[0];
            if (deployment == null) {
                throw new DeploymentException(target + " has nothing deployed");
            }
            switching = true; // reserved: nobody can deploy over the side being checked
        }
        // Outside the lock: handle() needs it, and a slow check must not block live traffic.
        boolean healthy = false;
        try {
            healthy = healthy(deployment);
        } finally {
            synchronized (this) {
                switching = healthy;
                verified = healthy;
            }
        }
        if (!healthy) {
            throw new DeploymentException(target + " (" + deployment.version() + ") failed its health check");
        }
        return target;
    }

    /**
     * Flips traffic to the reserved target in one assignment.
     *
     * @return the new live environment
     * @throws DeploymentException if no switch is in progress, or its health check is still
     *     running
     */
    public synchronized String completeSwitch() {
        requireVerifiedSwitch();
        rollbackTarget = live;
        live = other(live);
        switching = false;
        verified = false;
        return live;
    }

    /**
     * Cancels a reserved switch; the live side never changed.
     *
     * @throws DeploymentException if no switch is in progress, or its health check is still
     *     running
     */
    public synchronized void abortSwitch() {
        requireVerifiedSwitch();
        switching = false;
        verified = false;
    }

    private void requireVerifiedSwitch() {
        if (!switching) {
            throw new DeploymentException("no switch in progress");
        }
        if (!verified) {
            throw new DeploymentException("the health check is still running");
        }
    }

    /**
     * {@link #beginSwitch()} then {@link #completeSwitch()}.
     *
     * @return the new live environment
     * @throws DeploymentException as {@link #beginSwitch()}
     */
    public String switchOver() {
        beginSwitch();
        return completeSwitch();
    }

    /**
     * Sends traffic back to the previous environment at once, without a health check.
     *
     * @return the new live environment
     * @throws DeploymentException while switching, or when there is no rollback target
     */
    public synchronized String rollback() {
        if (switching) {
            throw new DeploymentException("a switch is in progress");
        }
        if (rollbackTarget == null) {
            throw new DeploymentException("nothing to roll back to");
        }
        String previous = live;
        live = rollbackTarget;
        rollbackTarget = previous;
        return live;
    }

    /**
     * Serves the request from the live environment.
     *
     * @param request the request
     * @return the live version's response
     */
    @Override
    public GatewayResponse handle(GatewayRequest request) {
        ServiceHandler handler;
        synchronized (this) {
            handler = envs.get(live)[0].handler();
        }
        return handler.handle(request);
    }

    /**
     * Runnable demo of the Blue/Green lesson: v1 serves from blue, v2 is deployed to the idle green
     * side without touching users, a health check gates the switch, one atomic flip moves all
     * traffic, and rollback flips back instantly because blue was never stopped. A broken release
     * fails its health check and the switch is refused.
     *
     * <p>Run from {@code designpatterns/java}:
     * {@code make run CLASS=microservices.bluegreen.BlueGreenDeployment}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Blue/Green: BlueGreenDeployment ==");
        Function<String, ServiceHandler> version = name -> r ->
                GatewayResponse.of(200, r.path().equals("/health") ? "ok" : name);
        BlueGreenDeployment bg = new BlueGreenDeployment("v1", version.apply("v1"));
        System.out.println("start -> live " + bg.live() + " (" + bg.versionOf(BLUE) + "), GET /orders -> "
                + bg.handle(GatewayRequest.get("/orders")).body());
        System.out.println("deploy(v2) -> went to " + bg.deploy("v2", version.apply("v2")) + ", users still get "
                + bg.handle(GatewayRequest.get("/orders")).body());
        System.out.println("switchOver() -> live " + bg.switchOver() + ", GET /orders -> "
                + bg.handle(GatewayRequest.get("/orders")).body());
        // Rollback is just another flip: the old version is still running on the other side.
        System.out.println("rollback() -> live " + bg.rollback() + ", GET /orders -> "
                + bg.handle(GatewayRequest.get("/orders")).body());
        bg.deploy("v3-broken", r -> GatewayResponse.of(500, "boom"));
        try {
            bg.switchOver();
        } catch (DeploymentException e) {
            System.out.println("deploy(v3-broken), switchOver() -> error: " + e.getMessage() + "; live stays "
                    + bg.live() + " (" + bg.versionOf(bg.live()) + ")");
        }
    }
}
