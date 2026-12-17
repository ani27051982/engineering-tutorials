package microservices.apigateway;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Maps request paths to service names by longest prefix match on path-segment boundaries.
 *
 * <p>A prefix {@code /users} matches {@code /users} and {@code /users/42} but <em>not</em>
 * {@code /usersx}: matching plain string prefixes would send {@code /usersx} to the user service.
 * The prefix {@code "/"} is a catch-all. When several prefixes match, the longest wins, so
 * {@code /users/admin/audit} goes to {@code /users/admin} rather than {@code /users}.
 *
 * <p>Complexity: O(routes) per lookup, fine for tens of routes. Real gateways use a trie keyed by
 * path segment for thousands.
 *
 * @author Animesh Kumar Dubey
 */
public final class Router {

    /**
     * One routing rule.
     *
     * @param prefix path prefix, starts with {@code /}, no trailing slash except the root
     * @param service name of the service that owns the prefix
     */
    public record Route(String prefix, String service) {
    }

    private final List<Route> routes = new ArrayList<>();

    /** Creates a router with no routes. */
    public Router() {
        // empty table
    }

    /**
     * Adds a route. Order does not matter: the longest matching prefix wins.
     *
     * @param prefix path prefix such as {@code /users}, or {@code /} for a catch-all
     * @param service service name
     * @return this router, for chaining
     * @throws IllegalArgumentException for a malformed prefix or a blank service
     */
    public Router addRoute(String prefix, String service) {
        if (prefix == null || !prefix.startsWith("/") || (prefix.length() > 1 && prefix.endsWith("/"))) {
            throw new IllegalArgumentException("prefix must start with '/' and not end with '/': " + prefix);
        }
        if (service == null || service.isBlank()) {
            throw new IllegalArgumentException("service must not be blank");
        }
        routes.add(new Route(prefix, service));
        return this;
    }

    /**
     * Finds the service for a path.
     *
     * @param path request path without query string, for example {@code /users/42}
     * @return the service of the longest matching prefix, or empty (HTTP 404) if none matches
     */
    public Optional<String> resolve(String path) {
        Route best = null;
        for (Route r : routes) {
            if (matches(r.prefix(), path) && (best == null || r.prefix().length() > best.prefix().length())) {
                best = r;
            }
        }
        return Optional.ofNullable(best).map(Route::service);
    }

    private static boolean matches(String prefix, String path) {
        // The '/' after the prefix is what enforces the segment boundary.
        return prefix.equals("/") || path.equals(prefix) || path.startsWith(prefix + "/");
    }
}
