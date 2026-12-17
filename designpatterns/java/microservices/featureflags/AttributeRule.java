package microservices.featureflags;

/**
 * Serve {@code value} when the context attribute {@code attribute} equals {@code equals} exactly.
 *
 * @param attribute attribute name, for example {@code "country"}
 * @param equals the exact, case-sensitive value to match
 * @param value what the flag evaluates to when the rule matches
 *
 * @author Animesh Kumar Dubey
 */
public record AttributeRule(String attribute, String equals, boolean value) {
}
