package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import creational.abstractfactory.LoginDialog;
import creational.abstractfactory.UnknownThemeException;
import creational.abstractfactory.WidgetFactories;
import creational.abstractfactory.WidgetFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * abstractfactory.json, plus named bugs of the Abstract Factory lesson.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class AbstractFactoryRegressionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final JsonNode FIXTURE = Fixtures.load("abstractfactory");

    /** Runs one independent op; an expected failure becomes "error". */
    private static Object apply(JsonNode op) {
        try {
            WidgetFactory factory = WidgetFactories.factoryFor(op.get(1).asText());
            return switch (op.get(0).asText()) {
                case "factory" -> factory.theme();
                case "button" -> factory.createButton(op.get(2).asText()).render();
                case "checkbox" -> factory.createCheckbox(op.get(2).asText(), op.get(3).asBoolean()).render();
                case "dialog" -> new LoginDialog(factory).render();
                default -> throw new AssertionError("unknown op " + op);
            };
        } catch (IllegalArgumentException e) { // UnknownThemeException is one too
            return Fixtures.ERROR;
        }
    }

    @Test
    void knownThemesMatchTheFixture() {
        assertEquals(Fixtures.strings(FIXTURE.get("themes")), WidgetFactories.themes());
    }

    @TestFactory
    Stream<DynamicTest> abstractFactoryCases() {
        return StreamSupport.stream(FIXTURE.get("cases").spliterator(), false)
                .map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
                    List<Object> got = new ArrayList<>();
                    c.get("ops").forEach(op -> got.add(apply(op)));
                    assertEquals(c.get("expected").toString(), MAPPER.valueToTree(got).toString());
                }));
    }

    @Test
    void factoryLookupMustNotFallBackToADefaultTheme() {
        // Bug: FACTORIES.getOrDefault(name, LightThemeFactory::new) gave typos the light theme.
        assertThrows(UnknownThemeException.class, () -> WidgetFactories.factoryFor("drak"));
    }

    @Test
    void dialogWidgetsMustAllComeFromTheGivenFactory() {
        // Bug: a dialog that built its Cancel button with new LightButton(...) mixed themes in dark mode.
        List<String> lines = new LoginDialog(WidgetFactories.factoryFor("dark")).render();
        assertTrue(lines.stream().allMatch(line -> line.startsWith("[Dark ")), lines.toString());
    }
}
