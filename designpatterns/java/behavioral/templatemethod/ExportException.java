package behavioral.templatemethod;

/**
 * Thrown for empty columns, a row of the wrong width or an unknown export
 * format.
 *
 * @author Animesh Kumar Dubey
 */
public final class ExportException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what was wrong
     */
    public ExportException(String message) {
        super(message);
    }
}
