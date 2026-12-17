package creational.abstractfactory;

/**
 * Concrete product: a button of the light theme. Made by {@link
 * LightThemeFactory}.
 *
 * @author Animesh Kumar Dubey
 */
public final class LightButton extends ThemedWidget implements Button {

    /**
     * Creates a light button.
     *
     * @param label the label, not blank
     * @throws IllegalArgumentException if the label is blank
     */
    public LightButton(String label) {
        super("light", label);
    }

    @Override
    public String render() {
        return "[" + themeTitle() + " Button: " + label() + "]";
    }
}
