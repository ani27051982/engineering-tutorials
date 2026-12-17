package creational.abstractfactory;

/**
 * Concrete factory: makes only dark widgets, so everything it builds matches.
 *
 * @author Animesh Kumar Dubey
 */
public final class DarkThemeFactory implements WidgetFactory {

    /** Creates the factory (it is stateless). */
    public DarkThemeFactory() {
        // stateless
    }

    @Override
    public String theme() {
        return "dark";
    }

    @Override
    public Button createButton(String label) {
        return new DarkButton(label);
    }

    @Override
    public Checkbox createCheckbox(String label, boolean checked) {
        return new DarkCheckbox(label, checked);
    }
}
