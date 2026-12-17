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

    /**
     * Runnable demo of the Abstract Factory lesson: the same {@code LoginDialog} code is built
     * with the light and the dark factory and always gets a matching family of widgets; toggling
     * the checkbox re-renders it; an unknown theme and a blank label are rejected.
     *
     * <p>Run from {@code designpatterns/java}:
     * {@code make run CLASS=creational.abstractfactory.LoginDialog}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Abstract Factory: LoginDialog ==");
        System.out.println("themes() -> " + WidgetFactories.themes());
        // The dialog only sees WidgetFactory, so it can never mix a light button with a dark checkbox.
        for (String theme : WidgetFactories.themes()) {
            LoginDialog dialog = new LoginDialog(WidgetFactories.factoryFor(theme));
            System.out.println("new LoginDialog(" + theme + ").render() -> " + dialog.render());
        }
        LoginDialog dark = new LoginDialog(WidgetFactories.factoryFor("dark"));
        dark.toggleRemember();
        System.out.println("dark toggleRemember() -> " + dark.render());
        WidgetFactory light = new LightThemeFactory();
        System.out.println("light createButton(\" Go \") -> " + light.createButton(" Go ").render()
                + " (label kept verbatim)");
        try {
            WidgetFactories.factoryFor("neon");
        } catch (UnknownThemeException e) {
            System.out.println("factoryFor(\"neon\") -> error: " + e.getMessage());
        }
        try {
            light.createCheckbox(" ", false);
        } catch (IllegalArgumentException e) {
            System.out.println("createCheckbox(\" \") -> error: " + e.getMessage());
        }
    }
}
