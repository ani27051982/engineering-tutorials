package creational.abstractfactory;

/**
 * Concrete product: a button of the dark theme. Made by {@link
 * DarkThemeFactory}.
 *
 * @author Animesh Kumar Dubey
 */
public final class DarkButton extends ThemedWidget implements Button {

    /**
     * Creates a dark button.
     *
     * @param label the label, not blank
     * @throws IllegalArgumentException if the label is blank
     */
    public DarkButton(String label) {
        super("dark", label);
    }

    @Override
    public String render() {
        return "[" + themeTitle() + " Button: " + label() + "]";
    }
}
