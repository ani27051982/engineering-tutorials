package com.tutorials.controlplane.settings;

/**
 * One key of a customer. Only its SHA-256 is stored. That is enough without a salt, because the
 * key is 32 random bytes and not a password that somebody could guess.
 *
 * @param hash      SHA-256 of the key text, 64 hex characters
 * @param expiresAt when it ends, milliseconds since 1970; 0 for never. Cut to whole seconds, as in the file
 * @author Animesh Kumar Dubey
 */
public record ApiKey(String hash, long expiresAt) {

    /** Cuts the end to whole seconds. */
    public ApiKey {
        expiresAt -= expiresAt % 1000;
    }

    /**
     * Whether the key can still be used.
     *
     * @param nowMs the time now
     * @return true before {@code expiresAt}
     */
    public boolean validAt(long nowMs) {
        return expiresAt == 0 || nowMs < expiresAt;
    }
}
