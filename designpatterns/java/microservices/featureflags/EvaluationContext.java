package microservices.featureflags;

import java.util.Map;

/**
 * Who is asking.
 *
 * @param userId the user's id; empty for an anonymous user
 * @param attributes attributes such as country or plan (copied)
 *
 * @author Animesh Kumar Dubey
 */
public record EvaluationContext(String userId, Map<String, String> attributes) {

    /**
     * Copies the attributes.
     *
     * @param userId the user's id; empty for anonymous
     * @param attributes attributes such as country or plan
     */
    public EvaluationContext {
        attributes = Map.copyOf(attributes);
    }

    /**
     * A user without attributes.
     *
     * @param userId the user's id
     * @return the context
     */
    public static EvaluationContext of(String userId) {
        return new EvaluationContext(userId, Map.of());
    }
}
