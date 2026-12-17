package creational.abstractfactory;

/**
 * Concrete product: a checkbox of the dark theme. Made by {@link
 * DarkThemeFactory}.
 *
 * @author Animesh Kumar Dubey
 */
public final class DarkCheckbox extends ThemedWidget implements Checkbox {

    private boolean checked;

    /**
     * Creates a dark checkbox.
     *
     * @param label the label, not blank
     * @param checked whether it starts ticked
     * @throws IllegalArgumentException if the label is blank
     */
    public DarkCheckbox(String label, boolean checked) {
        super("dark", label);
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
