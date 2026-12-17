package microservices.apicomposition;

/**
 * One optional part that failed, and why.
 *
 * @param part part name
 * @param message the downstream error's message
 *
 * @author Animesh Kumar Dubey
 */
public record PartFailure(String part, String message) {
}
