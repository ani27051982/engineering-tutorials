package com.tutorials.mcp.lesson05_security;

import java.util.Set;

/**
 * Who is calling, as established by the bearer token: a client id and the scopes it was granted.
 *
 * @param clientId stable id of the client application
 * @param scopes   granted scopes, for example {@code catalogue:read}
 * @author Animesh Kumar Dubey
 */
public record ClientPrincipal(String clientId, Set<String> scopes) {

    /** Scope that lets a client search and read. */
    public static final String READ = "catalogue:read";

    /** Scope that lets a client reserve books. */
    public static final String RESERVE = "catalogue:reserve";

    /** Key under which the principal is stored in the {@code McpTransportContext}. */
    public static final String CONTEXT_KEY = "catalogue.principal";

    /**
     * Whether this principal holds a scope.
     *
     * @param scope the scope
     * @return {@code true} if granted
     */
    public boolean has(String scope) {
        return scopes.contains(scope);
    }
}
