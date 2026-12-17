package microservices.sidecar;

/**
 * What the platform controls, separately from the application.
 *
 * @param authToken credential sent as {@code Authorization: Bearer <token>}; empty means none
 * @param retryIdempotent retry a failed {@code GET} once
 *
 * @author Animesh Kumar Dubey
 */
public record SidecarConfig(String authToken, boolean retryIdempotent) {

    /**
     * Rejects a null token (use the empty string for "no token").
     *
     * @param authToken credential, empty for none
     * @param retryIdempotent retry a failed GET once
     */
    public SidecarConfig {
        if (authToken == null) {
            throw new IllegalArgumentException("authToken must not be null; use \"\" for none");
        }
    }
}
