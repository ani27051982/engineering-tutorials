package microservices.healthcheck;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicLong;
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
 * {@code healthcheck.json}. {@code register} and {@code readiness} are
 * {@code synchronized}; {@code liveness} takes no lock, so it still answers while a readiness
 * check hangs.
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
    public HealthReport liveness() {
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

    /**
     * Runnable demo of the Health Check lesson on a fake clock: liveness answers "is the process
     * alive" and ignores dependencies, readiness aggregates the registered checks (a failing
     * non-critical check makes it DEGRADED but still 200, a failing critical one DOWN and 503),
     * results are cached for the TTL, and a check that throws counts as DOWN.
     *
     * <p>Run from {@code designpatterns/java}:
     * {@code make run CLASS=microservices.healthcheck.HealthChecker}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Health Check: HealthChecker ==");
        AtomicLong now = new AtomicLong();
        boolean[] dbUp = {true};
        boolean[] recsUp = {true};
        HealthChecker health = new HealthChecker(now::get, 5_000);
        health.register("database", true, () -> dbUp[0] ? CheckResult.up("ping 3 ms") : CheckResult.down("no ping"));
        health.register("recommendations", false, () -> recsUp[0] ? CheckResult.up("") : CheckResult.down("circuit open"));
        show("t=0 all up, readiness", health.readiness());
        recsUp[0] = false;
        // Still inside the TTL: the cached results are served, so the outage is not visible yet.
        now.set(1_000);
        show("t=1000 recommendations down (cached)", health.readiness());
        now.set(5_000);
        show("t=5000 cache expired", health.readiness());
        dbUp[0] = false;
        now.set(10_000);
        show("t=10000 database down", health.readiness());
        show("liveness", health.liveness());
        health.register("search", false, () -> {
            throw new IllegalStateException("search client not initialised");
        });
        now.set(15_000);
        show("t=15000 search check throws", health.readiness());
    }

    private static void show(String label, HealthReport report) {
        StringBuilder parts = new StringBuilder();
        // HealthReport keeps an unordered copy; sort by name so the demo prints the same every run.
        new TreeMap<>(report.components()).forEach((name, c) -> parts.append(parts.length() == 0 ? "" : ", ").append(name)
                .append('=').append(c.status()).append(c.details().isEmpty() ? "" : " (" + c.details() + ")"));
        System.out.println(label + " -> " + report.status() + " HTTP " + report.httpStatus()
                + (parts.length() == 0 ? "" : " [" + parts + "]"));
    }
}
