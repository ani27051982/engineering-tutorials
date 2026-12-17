package microservices.canary;

import java.util.List;
import microservices.apigateway.GatewayRequest;
import microservices.apigateway.GatewayResponse;
import microservices.apigateway.ServiceHandler;

/**
 * Sends a growing share of users to a new version and rolls it back on errors: a Canary release.
 *
 * <p>A user is on the canary when {@link StableHash#stableBucket} of their id is below the current
 * percentage, so a user keeps their version between requests and the canary group only grows as
 * {@link #promote()} walks through {@link #STAGES}. Each stage starts fresh metrics. While
 * {@link CanaryState#RUNNING}, once a stage has {@code minRequests} canary requests and
 * {@code errors * 1000 > thresholdPerMille * requests} (integers, no division), the release rolls
 * back to 0 percent by itself.
 *
 * <p>Not thread-safe; every public method is {@code synchronized} except {@link #serve}, which
 * calls the version outside the lock.
 *
 * @author Animesh Kumar Dubey
 */
public final class CanaryRelease {

    /** The promotion stages in percent. */
    public static final List<Integer> STAGES = List.of(1, 5, 25, 50, 100);
    /** Name of the current version. */
    public static final String STABLE = "stable";
    /** Name of the new version. */
    public static final String CANARY = "canary";

    private final ServiceHandler stable;
    private final ServiceHandler canary;
    private final int thresholdPerMille;
    private final int minRequests;
    private int percent;
    private CanaryState state = CanaryState.PENDING;
    private final int[] stableTotals = new int[2];
    private final int[] canaryTotals = new int[2];
    private final int[] stage = new int[2];

    /**
     * A pending release that judges a stage after its first canary request.
     *
     * @param stable the current version
     * @param canary the new version
     * @param thresholdPerMille highest tolerated canary error rate, 0..1000 (50 = 5 %)
     */
    public CanaryRelease(ServiceHandler stable, ServiceHandler canary, int thresholdPerMille) {
        this(stable, canary, thresholdPerMille, 1);
    }

    /**
     * A pending release at 0 percent.
     *
     * @param stable the current version
     * @param canary the new version
     * @param thresholdPerMille highest tolerated canary error rate, 0..1000 (50 = 5 %)
     * @param minRequests canary requests needed in a stage before its rate is judged, at least 1
     * @throws CanaryException for settings out of range
     */
    public CanaryRelease(ServiceHandler stable, ServiceHandler canary, int thresholdPerMille, int minRequests) {
        if (thresholdPerMille < 0 || thresholdPerMille > 1000) {
            throw new CanaryException("thresholdPerMille must be in 0..1000");
        }
        if (minRequests < 1) {
            throw new CanaryException("minRequests must be at least 1");
        }
        this.stable = stable;
        this.canary = canary;
        this.thresholdPerMille = thresholdPerMille;
        this.minRequests = minRequests;
    }

    /**
     * Share of users on the canary.
     *
     * @return 0..100
     */
    public synchronized int percent() {
        return percent;
    }

    /**
     * Where the release is in its lifecycle.
     *
     * @return the state
     */
    public synchronized CanaryState state() {
        return state;
    }

    /**
     * Moves to the next stage; the stage metrics start again.
     *
     * @return the new percentage
     * @throws CanaryException when complete or rolled back
     */
    public synchronized int promote() {
        if (state == CanaryState.COMPLETE || state == CanaryState.ROLLED_BACK) {
            throw new CanaryException("cannot promote a release that is " + state);
        }
        for (int s : STAGES) {
            if (s > percent) {
                percent = s;
                break;
            }
        }
        state = percent == 100 ? CanaryState.COMPLETE : CanaryState.RUNNING;
        stage[0] = 0;
        stage[1] = 0;
        return percent;
    }

    /**
     * Sends everybody back to stable.
     *
     * @throws CanaryException when already rolled back
     */
    public synchronized void rollback() {
        if (state == CanaryState.ROLLED_BACK) {
            throw new CanaryException("already rolled back");
        }
        percent = 0;
        state = CanaryState.ROLLED_BACK;
    }

    /**
     * The version a user sees at the current percentage.
     *
     * @param userId the user's id
     * @return {@link #CANARY} or {@link #STABLE}
     */
    public synchronized String route(String userId) {
        return StableHash.stableBucket(userId) < percent ? CANARY : STABLE;
    }

    private int[] totals(String version) {
        if (STABLE.equals(version)) {
            return stableTotals;
        }
        if (CANARY.equals(version)) {
            return canaryTotals;
        }
        throw new CanaryException("unknown version " + version);
    }

    /**
     * Counts one outcome; a canary failure may roll the release back.
     *
     * @param version {@link #STABLE} or {@link #CANARY}
     * @param ok whether the request succeeded
     * @throws CanaryException for an unknown version
     */
    public synchronized void record(String version, boolean ok) {
        int[] totals = totals(version);
        totals[0]++;
        totals[1] += ok ? 0 : 1;
        if (!CANARY.equals(version)) {
            return; // stable errors are not the canary's fault
        }
        stage[0]++;
        stage[1] += ok ? 0 : 1;
        // long maths: 1000 * a large request count must not overflow int.
        boolean tooManyErrors = (long) stage[1] * 1000 > (long) thresholdPerMille * stage[0];
        if (state == CanaryState.RUNNING && stage[0] >= minRequests && tooManyErrors) {
            rollback();
        }
    }

    /**
     * Routes the user, calls that version, records the outcome and returns the response.
     *
     * @param userId the user's id
     * @param request the request
     * @return the version's response ({@code 502} if it threw)
     */
    public GatewayResponse serve(String userId, GatewayRequest request) {
        String version = route(userId);
        GatewayResponse response;
        try {
            response = (CANARY.equals(version) ? canary : stable).handle(request);
        } catch (RuntimeException e) {
            response = GatewayResponse.of(502, version + " error: " + e.getMessage());
        }
        record(version, response.status() < 500);
        return response;
    }

    /**
     * Cumulative metrics of a version.
     *
     * @param version {@link #STABLE} or {@link #CANARY}
     * @return requests and errors
     * @throws CanaryException for an unknown version
     */
    public synchronized VersionMetrics metrics(String version) {
        int[] totals = totals(version);
        return new VersionMetrics(totals[0], totals[1]);
    }

    /**
     * The canary's metrics in the current stage, which the rollback rule looks at.
     *
     * @return requests and errors
     */
    public synchronized VersionMetrics stageMetrics() {
        return new VersionMetrics(stage[0], stage[1]);
    }

    /**
     * Runnable demo of the Canary lesson: users are placed in stable FNV-1a buckets 0..99, so the
     * same user always sees the same version. A healthy canary is promoted through the stages
     * 1, 5, 25, 50, 100 % (the share of 200 users on the canary is counted at each stage); a
     * broken canary is rolled back automatically once its error rate passes the threshold.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=microservices.canary.CanaryRelease}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Canary: CanaryRelease ==");
        System.out.println("stableBucket(user-1) -> " + StableHash.stableBucket("user-1") + ", again -> "
                + StableHash.stableBucket("user-1") + " (deterministic)");
        CanaryRelease good = new CanaryRelease(r -> GatewayResponse.of(200, "v1"), r -> GatewayResponse.of(200, "v2"), 50);
        System.out.println("healthy v2, state " + good.state() + ", stages " + STAGES);
        while (good.state() != CanaryState.COMPLETE) {
            int percent = good.promote();
            int onCanary = 0;
            for (int u = 0; u < 200; u++) {
                String user = "user-" + u;
                good.serve(user, GatewayRequest.get("/"));
                onCanary += CANARY.equals(good.route(user)) ? 1 : 0;
            }
            System.out.println("  promote() -> " + percent + " %: " + onCanary + " of 200 users on canary, state " + good.state());
        }

        CanaryRelease bad = new CanaryRelease(r -> GatewayResponse.of(200, "v1"), r -> GatewayResponse.of(500, "v2"), 50);
        bad.promote();
        System.out.println("broken v2, promote() -> " + bad.percent() + " %, route(user-1) -> " + bad.route("user-1"));
        // Threshold 50 per mille (5 %): one failed canary request out of one is far above it.
        GatewayResponse r = bad.serve("user-1", GatewayRequest.get("/"));
        System.out.println("serve(user-1) -> " + r.status() + ", state " + bad.state() + ", percent " + bad.percent()
                + ", canary metrics " + bad.metrics(CANARY));
        System.out.println("route(user-1) after rollback -> " + bad.route("user-1"));
        try {
            bad.promote();
        } catch (CanaryException e) {
            System.out.println("promote() after rollback -> error: " + e.getMessage());
        }
    }
}
