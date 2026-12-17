package creational.abstractfactory;

/**
 * Thrown by {@link WidgetFactories#factoryFor(String)} for an unknown or blank
 * theme name.
 *
 * @author Animesh Kumar Dubey
 */
public final class UnknownThemeException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param theme the name that was asked for
     */
    public UnknownThemeException(String theme) {
        super("unknown theme '" + theme + "'; known: " + WidgetFactories.themes());
    }
}
