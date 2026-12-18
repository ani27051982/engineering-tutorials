package com.tutorials.mcp.lesson05_security;

import java.util.List;

import io.modelcontextprotocol.server.transport.DefaultServerTransportSecurityValidator;
import io.modelcontextprotocol.server.transport.HeaderAccessor;
import io.modelcontextprotocol.server.transport.ServerHttpHeaderValidator;
import io.modelcontextprotocol.server.transport.ServerTransportSecurityException;

/**
 * Lesson 05: the HTTP gatekeeper, plugged into the SDK's servlet transport with
 * {@code httpHeaderValidator(...)}. It runs on every {@code POST}, {@code GET} and {@code DELETE}
 * before the request reaches MCP.
 *
 * <ol>
 *   <li><b>Origin and Host checks</b> (the SDK's {@link DefaultServerTransportSecurityValidator}):
 *       a browser page on another site can make a victim's browser call a server on
 *       {@code localhost}; DNS rebinding can even make it look same-origin. Rejecting unknown
 *       {@code Origin} (403) and {@code Host} (421) values closes that hole.</li>
 *   <li><b>Bearer token</b>: no token or an unknown token is a 401.</li>
 * </ol>
 *
 * <p>Limitation of this hook: it can only choose a status and a message. A production server that
 * follows the MCP authorization spec also returns {@code WWW-Authenticate: Bearer
 * resource_metadata="..."} on a 401 so the client can discover the authorization server; do that in
 * a servlet filter (or Spring Security, see the spring-ai-mcp module) in front of the transport.
 *
 * @author Animesh Kumar Dubey
 */
public final class BearerTokenValidator implements ServerHttpHeaderValidator {

    private final TokenRegistry tokens;

    private final ServerHttpHeaderValidator originAndHost = DefaultServerTransportSecurityValidator.builder()
            .allowedOrigins(List.of("http://localhost:*", "http://127.0.0.1:*"))
            .allowedHosts(List.of("localhost:*", "127.0.0.1:*"))
            .build();

    /**
     * Creates the validator.
     *
     * @param tokens the known tokens
     */
    public BearerTokenValidator(TokenRegistry tokens) {
        this.tokens = tokens;
    }

    @Override
    public void validate(HeaderAccessor headers) throws ServerTransportSecurityException {
        originAndHost.validate(headers);
        List<String> authorization = headers.getHeader("Authorization");
        String value = authorization == null || authorization.isEmpty() ? null : authorization.get(0);
        if (tokens.resolve(value).isEmpty()) {
            // Same message for "missing" and "wrong": do not tell an attacker which one it was.
            throw new ServerTransportSecurityException(401, "Unauthorized");
        }
    }
}
