package microservices.fallback;

/**
 * A value and the step of the chain that produced it.
 *
 * @param value the value served
 * @param source where it came from
 * @param <V> value type
 *
 * @author Animesh Kumar Dubey
 */
public record FallbackResult<V>(V value, FallbackSource source) {
}
