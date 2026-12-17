package creational.abstractfactory;

/**
 * Concrete factory: makes only light widgets, so everything it builds matches.
 *
 * @author Animesh Kumar Dubey
 */
public final class LightThemeFactory implements WidgetFactory {

    /** Creates the factory (it is stateless). */
    public LightThemeFactory() {
        // stateless
    }

    @Override
    public String theme() {
        return "light";
    }

    @Override
    public Button createButton(String label) {
        return new LightButton(label);
    }

    @Override
    public Checkbox createCheckbox(String label, boolean checked) {
        return new LightCheckbox(label, checked);
    }
}
