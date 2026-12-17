package com.tutorials.payments.webhook;

import com.tutorials.payments.support.Hashing;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Verifies the signature and age of an incoming webhook (example 5).
 *
 * <p>A webhook endpoint is a public URL: anyone can POST "payment succeeded" to it. The
 * checks, in order:
 * <ol>
 *   <li>parse {@code t=<unix seconds>} and every {@code v1=<hex>} from the header;</li>
 *   <li>reject a timestamp more than {@code tolerance} away from our clock (in either
 *       direction): a captured request cannot be replayed later;</li>
 *   <li>recompute HMAC-SHA256 over {@code t.rawBody} with each of our secrets and compare
 *       with each v1 value in <b>constant time</b> ({@link MessageDigest#isEqual}): an
 *       ordinary {@code equals} returns at the first differing byte, and timing that leaks
 *       the signature byte by byte.</li>
 * </ol>
 * Verify the <em>raw bytes</em> before parsing: re-serialising parsed JSON changes spacing
 * or key order and breaks the signature. Several secrets are accepted so the secret can be
 * rotated without downtime; several v1 values let the sender sign with old and new keys.
 *
 * <p>A valid signature proves who sent it, not that it is new: providers deliver at least
 * once, so the handler must also ignore event ids it has seen.
 *
 * @author Animesh Kumar Dubey
 */
public final class WebhookVerifier {

    /** A common default: five minutes. */
    public static final Duration DEFAULT_TOLERANCE = Duration.ofMinutes(5);

    private final List<String> secrets;
    private final Clock clock;
    private final Duration tolerance;

    /**
     * @param secrets   accepted secrets (current first, then any being rotated out)
     * @param clock     injected clock
     * @param tolerance largest accepted difference between the header time and now
     */
    public WebhookVerifier(List<String> secrets, Clock clock, Duration tolerance) {
        if (secrets.isEmpty()) {
            throw new IllegalArgumentException("at least one secret is required");
        }
        this.secrets = List.copyOf(secrets);
        this.clock = clock;
        this.tolerance = tolerance;
    }

    /**
     * @param rawBody the request body exactly as received
     * @param header  the signature header, or null if absent
     * @throws WebhookVerificationException if any check fails
     */
    public void verify(String rawBody, String header) {
        if (header == null || header.isBlank()) {
            throw new WebhookVerificationException(WebhookVerificationException.Reason.MISSING_HEADER);
        }
        Long timestamp = null;
        List<String> signatures = new ArrayList<>();
        for (String part : header.split(",")) {
            int eq = part.indexOf('=');
            if (eq < 0) {
                continue;
            }
            String k = part.substring(0, eq).trim();
            String v = part.substring(eq + 1).trim();
            if (k.equals("t")) {
                try {
                    timestamp = Long.parseLong(v);
                } catch (NumberFormatException e) {
                    throw new WebhookVerificationException(WebhookVerificationException.Reason.MALFORMED_HEADER);
                }
            } else if (k.equals("v1")) {
                signatures.add(v); // other schemes (v0, ...) are ignored, never trusted
            }
        }
        if (timestamp == null || signatures.isEmpty()) {
            throw new WebhookVerificationException(WebhookVerificationException.Reason.MALFORMED_HEADER);
        }
        long age = Math.abs(clock.instant().getEpochSecond() - timestamp);
        if (age > tolerance.toSeconds()) {
            throw new WebhookVerificationException(WebhookVerificationException.Reason.TIMESTAMP_OUTSIDE_TOLERANCE);
        }
        String signed = timestamp + "." + rawBody;
        for (String secret : secrets) {
            byte[] expected = Hashing.hmacSha256Hex(secret, signed).getBytes(StandardCharsets.US_ASCII);
            for (String candidate : signatures) {
                if (MessageDigest.isEqual(expected, candidate.getBytes(StandardCharsets.US_ASCII))) {
                    return;
                }
            }
        }
        throw new WebhookVerificationException(WebhookVerificationException.Reason.NO_VALID_SIGNATURE);
    }
}
