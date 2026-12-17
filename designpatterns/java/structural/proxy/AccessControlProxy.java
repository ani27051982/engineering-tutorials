package structural.proxy;

import java.util.Set;

/**
 * A protection proxy: checks the caller's role before forwarding. Proxies compose, so an
 * {@code AccessControlProxy} in front of a {@link CachingProxy} checks permissions on every call
 * yet still benefits from the cache.
 *
 * @author Animesh Kumar Dubey
 */
public final class AccessControlProxy implements DataService {

    private final DataService target;
    private final String role;
    private final Set<String> allowedRoles;

    /**
     * Creates the proxy for one caller.
     *
     * @param target the service to protect
     * @param role the caller's role
     * @param allowedRoles roles that may read
     */
    public AccessControlProxy(DataService target, String role, Set<String> allowedRoles) {
        this.target = target;
        this.role = role;
        this.allowedRoles = Set.copyOf(allowedRoles);
    }

    @Override
    public String fetch(String key) {
        // Check first: a denied request must never reach (or warm the cache of) the target.
        if (!allowedRoles.contains(role)) {
            throw new AccessDeniedException("role '" + role + "' may not read " + key);
        }
        return target.fetch(key);
    }
}
