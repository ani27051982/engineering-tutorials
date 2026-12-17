package microservices.featureflags;

/**
 * The decided value and the rule that decided it.
 *
 * @param value whether the feature is on
 * @param reason why
 */
public record Evaluation(boolean value, Reason reason) {
}
