package com.tutorials.payments.webhook;

import com.tutorials.payments.support.Hashing;

/**
 * Signs webhook payloads the way the provider does (example 5).
 *
 * <p>The signed text is {@code "<unix seconds>.<raw body>"}: including the timestamp means
 * an attacker who captured one request cannot re-send it later with a fresh timestamp,
 * because the signature would no longer match. The header carries both:
 * {@code t=1777622400,v1=5f2b...}. The format follows the scheme Stripe documents; others
 * (GitHub, Shopify, Slack) differ in names but not in idea.
 *
 * @author Animesh Kumar Dubey
 */
public final class WebhookSigner {

    private final String secret;

    /** @param secret the endpoint's signing secret, shared with the receiver */
    public WebhookSigner(String secret) {
        if (secret == null || secret.isEmpty()) {
            throw new IllegalArgumentException("secret is required");
        }
        this.secret = secret;
    }

    /**
     * @param payload       raw body
     * @param unixSeconds   signing time
     * @return the v1 signature: hex HMAC-SHA256 of {@code t.payload}
     */
    public String signature(String payload, long unixSeconds) {
        return Hashing.hmacSha256Hex(secret, unixSeconds + "." + payload);
    }

    /**
     * @param payload     raw body
     * @param unixSeconds signing time
     * @return the full header value {@code t=...,v1=...}
     */
    public String header(String payload, long unixSeconds) {
        return "t=" + unixSeconds + ",v1=" + signature(payload, unixSeconds);
    }
}
