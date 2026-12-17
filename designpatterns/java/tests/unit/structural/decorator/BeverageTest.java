package unit.structural.decorator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import structural.decorator.Beverage;
import structural.decorator.CoffeeShop;
import structural.decorator.Espresso;
import structural.decorator.HouseBlend;
import structural.decorator.Milk;
import structural.decorator.Sugar;
import structural.decorator.Whip;

/**
 * Unit tests for Beverage.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BeverageTest {

    @Test
    void basesHaveTheirMenuPrice() {
        assertEquals(200, new Espresso().costCents());
        assertEquals(150, new HouseBlend().costCents());
    }

    @Test
    void decoratorsAddPriceAndName() {
        Beverage b = new Sugar(new Milk(new HouseBlend()));
        assertEquals(150 + 50 + 20, b.costCents());
        assertEquals("House Blend, Milk, Sugar", b.description());
    }

    @Test
    void sameDecoratorCanBeAppliedTwice() {
        Beverage b = new Whip(new Whip(new Espresso()));
        assertEquals(340, b.costCents());
        assertEquals("Espresso, Whip, Whip", b.description());
    }

    @Test
    void orderBuildsFromMenuKeys() {
        assertEquals("Espresso", CoffeeShop.order("espresso", List.of()).description());
        assertEquals(290, CoffeeShop.order("house_blend", List.of("milk", "sugar", "whip")).costCents());
    }

    @Test
    void unknownKeysAndNullAreErrors() {
        assertThrows(IllegalArgumentException.class, () -> CoffeeShop.order("tea", List.of()));
        assertThrows(IllegalArgumentException.class, () -> CoffeeShop.order("espresso", List.of("caramel")));
        assertThrows(IllegalArgumentException.class, () -> new Milk(null));
    }
}
