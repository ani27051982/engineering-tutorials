package creational.abstractfactory;

import java.util.List;

/**
 * The client of the Abstract Factory lesson: a small login form built entirely through the
 * {@link WidgetFactory} it is given. It depends only on the abstract types, so the same code shows
 * a light or a dark dialog, and its widgets always match.
 *
 * @author Animesh Kumar Dubey
 */
public final class LoginDialog {

    private final WidgetFactory factory;
    private final Checkbox remember;
    private final Button logIn;
    private final Button cancel;

    /**
     * Builds the dialog's widgets, all through {@code factory}.
     *
     * @param factory the family to use, not null
     */
    public LoginDialog(WidgetFactory factory) {
        this.factory = factory;
        this.remember = factory.createCheckbox("Remember me", false);
        this.logIn = factory.createButton("Log in");
        this.cancel = factory.createButton("Cancel");
    }

    /**
     * The theme of the factory the dialog was built with.
     *
     * @return the theme name
     */
    public String theme() {
        return factory.theme();
    }

    /** Ticks or unticks the "Remember me" checkbox. */
    public void toggleRemember() {
        remember.toggle();
    }

    /**
     * Renders every widget.
     *
     * @return the checkbox, then "Log in", then "Cancel"
     */
    public List<String> render() {
        return List.of(remember.render(), logIn.render(), cancel.render());
    }
}
