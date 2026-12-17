package creational.abstractfactory;

import java.util.Locale;

/**
 * Shared state of every concrete product: a theme and a label. The products of one family differ
 * only in their theme, so the label check and the rendering prefix live here once.
 *
 * @author Animesh Kumar Dubey
 */
abstract class ThemedWidget {

    private final String theme;
    private final String label;

    /**
     * Stores a validated label.
     *
     * @param theme theme of the family, lower case
     * @param label label shown to the user, kept verbatim
     * @throws IllegalArgumentException if the label is null, empty or only whitespace
     */
    ThemedWidget(String theme, String label) {
        // Kept verbatim, not trimmed: what the caller passed is what the user sees.
        if (label == null || label.isBlank()) {
            throw new IllegalArgumentException("a widget label must not be blank");
        }
        this.theme = theme;
        this.label = label;
    }

    /**
     * The family this widget belongs to.
     *
     * @return the theme name
     */
    public final String theme() {
        return theme;
    }

    /**
     * The label as given.
     *
     * @return the label
     */
    public final String label() {
        return label;
    }

    /**
     * The capitalised theme used in renderings, for example {@code Light}.
     *
     * @return the display name of the theme
     */
    final String themeTitle() {
        return theme.substring(0, 1).toUpperCase(Locale.ROOT) + theme.substring(1);
    }
}
