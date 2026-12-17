package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import structural.decorator.Beverage;
import structural.decorator.CoffeeShop;
import structural.decorator.Espresso;
import structural.decorator.HouseBlend;
import structural.decorator.Milk;
import structural.decorator.Sugar;
import structural.decorator.Whip;

/**
 * decorator.json: coffee prices and descriptions.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class StructuralFixturesTest {

    private static final JsonNode DECORATOR = Fixtures.load("decorator");

    @Test
    void menuPricesInCodeMatchTheFixtureMenu() {
        JsonNode menu = DECORATOR.get("menu");
        assertEquals(menu.at("/bases/espresso").asInt(), Espresso.PRICE_CENTS);
        assertEquals(menu.at("/bases/house_blend").asInt(), HouseBlend.PRICE_CENTS);
        assertEquals(menu.at("/addons/milk").asInt(), Milk.PRICE_CENTS);
        assertEquals(menu.at("/addons/sugar").asInt(), Sugar.PRICE_CENTS);
        assertEquals(menu.at("/addons/whip").asInt(), Whip.PRICE_CENTS);
    }

    @TestFactory
    Stream<DynamicTest> decoratorCases() {
        return Stream.iterate(0, i -> i < DECORATOR.get("cases").size(), i -> i + 1).map(i -> {
            JsonNode c = DECORATOR.get("cases").get(i);
            String label = c.get("base").asText() + " + " + Fixtures.strings(c.get("addons"));
            return DynamicTest.dynamicTest(label, () -> {
                Beverage b = CoffeeShop.order(c.get("base").asText(), Fixtures.strings(c.get("addons")));
                assertEquals(c.get("expected_cost").asInt(), b.costCents());
                assertEquals(c.get("expected_description").asText(), b.description());
            });
        });
    }
}
