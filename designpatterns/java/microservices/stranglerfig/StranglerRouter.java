package microservices.stranglerfig;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import microservices.apigateway.GatewayRequest;
import microservices.apigateway.GatewayResponse;
import microservices.apigateway.ServiceHandler;

/**
 * Replaces a legacy system one route at a time: the Strangler Fig pattern.
 *
 * <p>Every path prefix that has been migrated goes to the modern service; everything else goes to
 * legacy. A prefix in shadow mode is still answered by legacy, but its GETs are also sent to the
 * modern service and any difference is logged, so new code meets real traffic before anyone
 * depends on it. Prefixes match on path-segment boundaries and the longest one wins, exactly as in
 * the API gateway's router. {@link #rollback} removes a prefix: legacy is back at once.
 *
 * <p>The router is itself a {@link ServiceHandler}; it is not thread-safe (synchronise externally).
 *
 * @author Animesh Kumar Dubey
 */
public final class StranglerRouter implements ServiceHandler {

    /** Name returned by {@link #route} for the legacy system. */
    public static final String LEGACY = "legacy";
    /** Name returned by {@link #route} for the modern service. */
    public static final String MODERN = "modern";

    private final ServiceHandler legacy;
    private final ServiceHandler modern;
    private final Map<String, RouteMode> modes = new TreeMap<>();
    private final List<String> mismatches = new ArrayList<>();

    /**
     * Fronts both systems; at first everything goes to legacy.
     *
     * @param legacy the system being replaced
     * @param modern the replacement
     */
    public StranglerRouter(ServiceHandler legacy, ServiceHandler modern) {
        this.legacy = legacy;
        this.modern = modern;
    }

    private static void check(String prefix) {
        boolean valid = prefix != null && prefix.startsWith("/") && (prefix.equals("/") || !prefix.endsWith("/"));
        if (!valid) {
            throw new StranglerException("prefix must start with '/' and not end with '/': " + prefix);
        }
    }

    /**
     * Starts shadowing a prefix.
     *
     * @param prefix path prefix
     * @throws StranglerException if the prefix is invalid or already routed
     */
    public void shadow(String prefix) {
        check(prefix);
        if (modes.containsKey(prefix)) {
            throw new StranglerException(prefix + " is already " + modes.get(prefix).label());
        }
        modes.put(prefix, RouteMode.SHADOW);
    }

    /**
     * Sends a prefix to the modern service (from nothing or from shadow).
     *
     * @param prefix path prefix
     * @throws StranglerException if the prefix is invalid or already migrated
     */
    public void migrate(String prefix) {
        check(prefix);
        if (modes.get(prefix) == RouteMode.MIGRATED) {
            throw new StranglerException(prefix + " is already migrated");
        }
        modes.put(prefix, RouteMode.MIGRATED);
    }

    /**
     * Forgets a prefix so that legacy serves it again.
     *
     * @param prefix a routed prefix
     * @throws StranglerException if the prefix is not routed
     */
    public void rollback(String prefix) {
        if (modes.remove(prefix) == null) {
            throw new StranglerException(prefix + " is not migrated or shadowed");
        }
    }

    private RouteMode modeFor(String path) {
        RouteMode best = null;
        int bestLength = -1;
        for (Map.Entry<String, RouteMode> e : modes.entrySet()) {
            String prefix = e.getKey();
            // Whole segments only: "/orders" must not capture "/ordersx".
            boolean matches = prefix.equals("/") || path.equals(prefix) || path.startsWith(prefix + "/");
            if (matches && prefix.length() > bestLength) {
                best = e.getValue();
                bestLength = prefix.length();
            }
        }
        return best;
    }

    /**
     * Who answers a path (shadowed paths are answered by legacy).
     *
     * @param path request path
     * @return {@link #MODERN} or {@link #LEGACY}
     */
    public String route(String path) {
        return modeFor(path) == RouteMode.MIGRATED ? MODERN : LEGACY;
    }

    /**
     * Serves the request; in shadow mode a GET is also compared with the modern answer.
     *
     * @param request the request
     * @return the answer of the system that owns the path
     */
    @Override
    public GatewayResponse handle(GatewayRequest request) {
        RouteMode mode = modeFor(request.path());
        if (mode == RouteMode.MIGRATED) {
            return modern.handle(request);
        }
        GatewayResponse response = legacy.handle(request);
        // Shadowing a write would perform it twice (two orders, two charges).
        if (mode == RouteMode.SHADOW && request.method().equals("GET")) {
            compare(request, response);
        }
        return response;
    }

    private void compare(GatewayRequest request, GatewayResponse fromLegacy) {
        String modernText;
        boolean same;
        try {
            GatewayResponse fromModern = modern.handle(request);
            modernText = fromModern.status() + ":" + fromModern.body();
            same = fromModern.status() == fromLegacy.status() && fromModern.body().equals(fromLegacy.body());
        } catch (RuntimeException e) {
            // A broken shadow must never affect the user.
            modernText = "error";
            same = false;
        }
        if (!same) {
            mismatches.add(request.method() + " " + request.path() + " legacy=" + fromLegacy.status() + ":"
                    + fromLegacy.body() + " modern=" + modernText);
        }
    }

    /**
     * Shadow differences, oldest first.
     *
     * @return a copy of the mismatch log
     */
    public List<String> mismatches() {
        return List.copyOf(mismatches);
    }

    /**
     * Every routed prefix as {@code "<prefix>=<mode>"}, sorted by prefix.
     *
     * @return the route table
     */
    public List<String> routes() {
        List<String> out = new ArrayList<>();
        modes.forEach((prefix, mode) -> out.add(prefix + "=" + mode.label()));
        return out;
    }
}
