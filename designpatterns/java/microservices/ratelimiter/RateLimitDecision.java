package microservices.ratelimiter;

/**
 * The answer to one request.
 *
 * @param allowed whether the request may proceed
 * @param retryAfterMillis 0 when allowed; otherwise the wait after which one token will be there
 *     (rounded up, so waiting exactly this long succeeds)
 * @param remaining whole tokens left after this request (0 when rejected)
 *
 * @author Animesh Kumar Dubey
 */
public record RateLimitDecision(boolean allowed, long retryAfterMillis, long remaining) {
}
