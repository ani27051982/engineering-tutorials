package com.tutorials.mcp.lesson05_security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Maps bearer tokens to principals. A teaching stand-in for an OAuth 2.1 authorization server plus
 * token introspection (or JWT validation), which is what the MCP authorization spec expects for
 * HTTP servers.
 *
 * <p>Two habits worth copying even in a toy: tokens are stored <b>hashed</b> (a dump of this map
 * does not leak usable credentials), and lookups compare hashes, so the lookup time does not depend
 * on how many leading characters of a guessed token were right.
 *
 * @author Animesh Kumar Dubey
 */
public final class TokenRegistry {

    private final Map<String, ClientPrincipal> byTokenHash = new ConcurrentHashMap<>();

    /**
     * Registers a token.
     *
     * @param token     the raw token (only its hash is kept)
     * @param principal who it identifies
     * @return this registry
     */
    public TokenRegistry register(String token, ClientPrincipal principal) {
        byTokenHash.put(sha256(token), principal);
        return this;
    }

    /**
     * Resolves an {@code Authorization} header value.
     *
     * @param authorizationHeader for example {@code Bearer abc}; may be {@code null}
     * @return the principal, if the header carries a known token
     */
    public Optional<ClientPrincipal> resolve(String authorizationHeader) {
        if (authorizationHeader == null || !authorizationHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return Optional.empty();
        }
        String token = authorizationHeader.substring(7).trim();
        if (token.isEmpty()) {
            return Optional.empty();
        }
        return Optional.ofNullable(byTokenHash.get(sha256(token)));
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
