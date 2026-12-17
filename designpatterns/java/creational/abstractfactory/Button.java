package creational.abstractfactory;

/**
 * Abstract product A of the widget kit: a clickable button of one theme.
 *
 * @author Animesh Kumar Dubey
 */
public interface Button {

    /**
     * The family this button belongs to.
     *
     * @return {@code "light"} or {@code "dark"}
     */
    String theme();

    /**
     * The label, exactly as it was given.
     *
     * @return the label
     */
    String label();

    /**
     * Text rendering of the widget.
     *
     * @return for example {@code [Light Button: OK]}
     */
    String render();
}
