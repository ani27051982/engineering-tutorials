package creational.abstractfactory;

/**
 * Concrete product: a checkbox of the light theme. Made by {@link
 * LightThemeFactory}.
 *
 * @author Animesh Kumar Dubey
 */
public final class LightCheckbox extends ThemedWidget implements Checkbox {

    private boolean checked;

    /**
     * Creates a light checkbox.
     *
     * @param label the label, not blank
     * @param checked whether it starts ticked
     * @throws IllegalArgumentException if the label is blank
     */
    public LightCheckbox(String label, boolean checked) {
        super("light", label);
        this.checked = checked;
    }

    @Override
    public boolean isChecked() {
        return checked;
    }

    @Override
    public void toggle() {
        checked = !checked;
    }

    @Override
    public String render() {
        return "[" + themeTitle() + " Checkbox: " + (checked ? "x" : "_") + " " + label() + "]";
    }
}
