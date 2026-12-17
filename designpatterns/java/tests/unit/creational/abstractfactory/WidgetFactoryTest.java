package unit.creational.abstractfactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import creational.abstractfactory.Button;
import creational.abstractfactory.Checkbox;
import creational.abstractfactory.DarkThemeFactory;
import creational.abstractfactory.LightButton;
import creational.abstractfactory.LightThemeFactory;
import creational.abstractfactory.LoginDialog;
import creational.abstractfactory.UnknownThemeException;
import creational.abstractfactory.WidgetFactories;
import creational.abstractfactory.WidgetFactory;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Unit tests for WidgetFactory.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class WidgetFactoryTest {

    @Test
    void lightFactoryMakesOnlyLightProducts() {
        WidgetFactory factory = new LightThemeFactory();
        Button button = factory.createButton("OK");
        Checkbox box = factory.createCheckbox("Remember me", true);
        assertEquals(List.of("light", "light", "light"), List.of(factory.theme(), button.theme(), box.theme()));
        assertEquals("[Light Button: OK]", button.render());
        assertEquals("[Light Checkbox: x Remember me]", box.render());
    }

    @Test
    void darkFactoryMakesOnlyDarkProducts() {
        WidgetFactory factory = new DarkThemeFactory();
        assertEquals("[Dark Button: OK]", factory.createButton("OK").render());
        assertEquals("[Dark Checkbox: _ Subscribe]", factory.createCheckbox("Subscribe", false).render());
    }

    @Test
    void checkboxToggleFlipsTheMark() {
        Checkbox box = new DarkThemeFactory().createCheckbox("Remember me", false);
        box.toggle();
        assertTrue(box.isChecked());
        assertEquals("[Dark Checkbox: x Remember me]", box.render());
        box.toggle();
        assertFalse(box.isChecked());
    }

    @Test
    void lookupTrimsAndIgnoresCase() {
        assertInstanceOf(DarkThemeFactory.class, WidgetFactories.factoryFor("  Dark "));
        assertInstanceOf(LightThemeFactory.class, WidgetFactories.factoryFor("LIGHT"));
        assertEquals(List.of("dark", "light"), WidgetFactories.themes());
    }

    @ParameterizedTest
    @ValueSource(strings = {"blue", "", "   "})
    void lookupRejectsUnknownOrBlankThemes(String name) {
        assertThrows(UnknownThemeException.class, () -> WidgetFactories.factoryFor(name));
        assertThrows(IllegalArgumentException.class, () -> WidgetFactories.factoryFor(null));
    }

    @Test
    void labelsAreKeptVerbatimButBlankLabelsFail() {
        assertEquals(" Go ", new LightButton(" Go ").label());
        assertThrows(IllegalArgumentException.class, () -> new LightThemeFactory().createButton(""));
        assertThrows(IllegalArgumentException.class, () -> new DarkThemeFactory().createCheckbox("  ", true));
    }

    @Test
    void loginDialogUsesOneFamily() {
        LoginDialog dialog = new LoginDialog(WidgetFactories.factoryFor("dark"));
        dialog.toggleRemember();
        assertEquals("dark", dialog.theme());
        assertEquals(List.of("[Dark Checkbox: x Remember me]", "[Dark Button: Log in]", "[Dark Button: Cancel]"),
                dialog.render());
    }

    @Test
    void aNewFamilyNeedsNoChangeInTheClient() {
        // A high-contrast family written outside the package: the dialog code is untouched.
        WidgetFactory contrast = new WidgetFactory() {
            @Override
            public String theme() {
                return "contrast";
            }

            @Override
            public Button createButton(String label) {
                return new Button() {
                    @Override
                    public String theme() {
                        return "contrast";
                    }

                    @Override
                    public String label() {
                        return label;
                    }

                    @Override
                    public String render() {
                        return "[Contrast Button: " + label + "]";
                    }
                };
            }

            @Override
            public Checkbox createCheckbox(String label, boolean checked) {
                Checkbox light = new LightThemeFactory().createCheckbox(label, checked);
                return new Checkbox() {
                    @Override
                    public String theme() {
                        return "contrast";
                    }

                    @Override
                    public String label() {
                        return light.label();
                    }

                    @Override
                    public boolean isChecked() {
                        return light.isChecked();
                    }

                    @Override
                    public void toggle() {
                        light.toggle();
                    }

                    @Override
                    public String render() {
                        return light.render().replace("Light", "Contrast");
                    }
                };
            }
        };
        assertEquals(List.of("[Contrast Checkbox: _ Remember me]", "[Contrast Button: Log in]",
                "[Contrast Button: Cancel]"), new LoginDialog(contrast).render());
    }
}
