package microservices.healthcheck;

import java.util.Map;
import java.util.TreeMap;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Liveness and readiness probes over registered component checks: the Health Check pattern.
 *
 * <ul>
 *   <li><b>Liveness</b> ("is this process broken? restart it") runs only the liveness probe. It
 *       never looks at dependencies: restarting every instance because the database is down fixes
 *       nothing and turns an outage into a restart storm.</li>
 *   <li><b>Readiness</b> ("send me traffic?") runs every component check: a critical component DOWN
 *       makes the service DOWN (HTTP 503), a non-critical one DEGRADED (HTTP 200, keep serving),
 *       otherwise UP (200).</li>
 * </ul>
 *
 * <p>Checks can be expensive and probes are frequent, so each component's result is cached for
 * {@code ttlMillis} on the injected clock: reused while {@code now - checkedAt < ttlMillis}. A check
 * that throws is DOWN with the exception's message; it never breaks the endpoint. Behaviour matches
 * {@code healthcheck.json}. Public methods are {@code synchronized}.
 *
 * @author Animesh Kumar Dubey
 */
public final class HealthChecker {

    private final LongSupplier clock;
    private final long ttlMillis;
    private final Supplier<CheckResult> livenessProbe;
    private final Map<String, Component> components = new TreeMap<>();

    /** A registered component with its cached result. */
    private static final class Component {
        final boolean critical;
        final Supplier<CheckResult> check;
        CheckResult last;
        long checkedAt;

        Component(boolean critical, Supplier<CheckResult> check) {
            this.critical = critical;
            this.check = check;
        }
    }

    /**
     * A checker whose liveness probe always answers UP (a process that can answer is alive).
     *
     * @param clock current time in milliseconds
     * @param ttlMillis how long a component's result is reused, 0 = never
     */
    public HealthChecker(LongSupplier clock, long ttlMillis) {
        this(clock, ttlMillis, () -> CheckResult.up(""));
    }

    /**
     * A checker with its own liveness probe.
     *
     * @param clock current time in milliseconds
     * @param ttlMillis how long a component's result is reused, 0 = never
     * @param livenessProbe answers "is the process itself healthy?"
     * @throws IllegalArgumentException if {@code ttlMillis} is negative
     */
    public HealthChecker(LongSupplier clock, long ttlMillis, Supplier<CheckResult> livenessProbe) {
        if (ttlMillis < 0) {
            throw new IllegalArgumentException("ttlMillis must be >= 0");
        }
        this.clock = clock;
        this.ttlMillis = ttlMillis;
        this.livenessProbe = livenessProbe;
    }

    /**
     * Adds a component.
     *
     * @param name unique, non-empty name
     * @param critical whether its DOWN makes the whole service DOWN
     * @param check the check to run
     * @throws IllegalArgumentException for an empty or duplicate name
     */
    public synchronized void register(String name, boolean critical, Supplier<CheckResult> check) {
        if (name == null || name.isEmpty()) {
            throw new IllegalArgumentException("name must not be empty");
        }
        if (components.containsKey(name)) {
            throw new IllegalArgumentException("component '" + name + "' already registered");
        }
        components.put(name, new Component(critical, check));
    }

    /**
     * The liveness probe: runs only the liveness check, never the components, never cached.
     *
     * @return UP/200 or DOWN/503, with no components
     */
    public synchronized HealthReport liveness() {
        return run(livenessProbe).status() == HealthStatus.UP
                ? new HealthReport(HealthStatus.UP, 200, Map.of())
                : new HealthReport(HealthStatus.DOWN, 503, Map.of());
    }

    /**
     * The readiness probe: every component (cached for the TTL), aggregated.
     *
     * @return UP/200, DEGRADED/200 or DOWN/503 with every component's result
     */
    public synchronized HealthReport readiness() {
        long now = clock.getAsLong();
        Map<String, ComponentHealth> results = new TreeMap<>();
        boolean criticalDown = false;
        boolean anyDown = false;
        for (Map.Entry<String, Component> entry : components.entrySet()) {
            Component c = entry.getValue();
            if (c.last == null || now - c.checkedAt >= ttlMillis) {
                c.last = run(c.check);
                c.checkedAt = now;
            }
            results.put(entry.getKey(), new ComponentHealth(entry.getKey(), c.last.status(), c.critical,
                    c.last.details()));
            if (c.last.status() == HealthStatus.DOWN) {
                anyDown = true;
                criticalDown |= c.critical;
            }
        }
        if (criticalDown) {
            return new HealthReport(HealthStatus.DOWN, 503, results);
        }
        // DEGRADED still answers 200: the instance serves its core traffic, dashboards see the rest.
        return new HealthReport(anyDown ? HealthStatus.DEGRADED : HealthStatus.UP, 200, results);
    }

    /** Runs one check; an exception is a DOWN result, and anything but UP counts as DOWN. */
    private static CheckResult run(Supplier<CheckResult> check) {
        try {
            CheckResult result = check.get();
            if (result == null || result.status() != HealthStatus.UP) {
                return CheckResult.down(result == null ? "check returned nothing" : result.details());
            }
            return result;
        } catch (RuntimeException e) {
            return CheckResult.down("check failed: " + e.getMessage());
        }
    }
}
