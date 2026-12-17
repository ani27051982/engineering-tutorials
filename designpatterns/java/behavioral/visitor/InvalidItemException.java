package behavioral.visitor;

/**
 * Thrown for an empty item name, a negative price or weight, or an unknown item
 * kind.
 *
 * @author Animesh Kumar Dubey
 */
public final class InvalidItemException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what was wrong
     */
    public InvalidItemException(String message) {
        super(message);
    }
}
