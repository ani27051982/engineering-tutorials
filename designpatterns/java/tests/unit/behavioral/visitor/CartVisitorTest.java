package unit.behavioral.visitor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import behavioral.visitor.Book;
import behavioral.visitor.CartItem;
import behavioral.visitor.CartItems;
import behavioral.visitor.CartVisitor;
import behavioral.visitor.Electronics;
import behavioral.visitor.Food;
import behavioral.visitor.InvalidItemException;
import behavioral.visitor.ShippingVisitor;
import behavioral.visitor.ShoppingCart;
import behavioral.visitor.TaxVisitor;
import behavioral.visitor.WeightVisitor;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for CartVisitor.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CartVisitorTest {

    /** Records which visit method ran, to prove the double dispatch. */
    private static final class RecordingVisitor implements CartVisitor {
        final List<String> calls = new ArrayList<>();

        @Override
        public void visitBook(Book book) {
            calls.add("book:" + book.name());
        }

        @Override
        public void visitElectronics(Electronics item) {
            calls.add("electronics:" + item.name());
        }

        @Override
        public void visitFood(Food item) {
            calls.add("food:" + item.name());
        }
    }

    private static ShoppingCart sampleCart() {
        return new ShoppingCart().add(new Book("Dune", 1999, 400)).add(new Electronics("Headphones", 4999, 250))
                .add(new Food("Coffee", 1250, 1000));
    }

    private static long shippingOf(CartItem item) {
        ShippingVisitor shipping = new ShippingVisitor();
        item.accept(shipping);
        return shipping.perItemCents().get(0);
    }

    @Test
    void acceptCallsTheMethodForTheItemsOwnKindInCartOrder() {
        RecordingVisitor visitor = new RecordingVisitor();
        sampleCart().accept(visitor);
        assertEquals(List.of("book:Dune", "electronics:Headphones", "food:Coffee"), visitor.calls);
    }

    @Test
    void taxRatesPerKindAndTotal() {
        TaxVisitor tax = new TaxVisitor();
        sampleCart().accept(tax);
        assertEquals(List.of(0L, 900L, 63L), tax.perItemCents()); // 899.82 -> 900, 62.5 -> 63
        assertEquals(963, tax.totalCents());
    }

    @Test
    void taxRoundsHalfUp() {
        TaxVisitor tax = new TaxVisitor();
        new ShoppingCart().add(new Electronics("Cable", 250, 1)).add(new Food("Gum", 10, 1)).add(new Food("Bit", 9, 1))
                .accept(tax);
        assertEquals(List.of(45L, 1L, 0L), tax.perItemCents()); // 45.0, 0.5 -> 1, 0.45 -> 0
    }

    @Test
    void shippingBoundaries() {
        assertEquals(199, shippingOf(new Book("b", 1, 500)));
        assertEquals(399, shippingOf(new Book("b", 1, 501)));
        assertEquals(499, shippingOf(new Electronics("e", 1, 0)));
        assertEquals(599, shippingOf(new Electronics("e", 1, 1)));
        assertEquals(599, shippingOf(new Electronics("e", 1, 1000)));
        assertEquals(699, shippingOf(new Electronics("e", 1, 1001)));
        assertEquals(150, shippingOf(new Food("f", 1, 0)));
        assertEquals(150, shippingOf(new Food("f", 1, 600)));
        assertEquals(175, shippingOf(new Food("f", 1, 601)));
    }

    @Test
    void weightVisitorIsANewOperationWithoutTouchingItems() {
        WeightVisitor weight = new WeightVisitor();
        sampleCart().accept(weight);
        assertEquals(1650, weight.totalGrams());
    }

    @Test
    void emptyCartGivesZeroTotals() {
        TaxVisitor tax = new TaxVisitor();
        ShippingVisitor shipping = new ShippingVisitor();
        ShoppingCart cart = new ShoppingCart();
        cart.accept(tax);
        cart.accept(shipping);
        assertEquals(List.of(), tax.perItemCents());
        assertEquals(0, tax.totalCents());
        assertEquals(0, shipping.totalCents());
    }

    @Test
    void itemsIsAnUnmodifiableCopyInInsertionOrder() {
        ShoppingCart cart = sampleCart();
        assertThrows(UnsupportedOperationException.class, () -> cart.items().clear());
        assertEquals(List.of("Dune", "Headphones", "Coffee"), cart.items().stream().map(CartItem::name).toList());
    }

    @Test
    void invalidItemsAreRejected() {
        assertThrows(InvalidItemException.class, () -> new Book("", 1, 1));
        assertThrows(InvalidItemException.class, () -> new Food("x", -1, 1));
        assertThrows(InvalidItemException.class, () -> new Electronics("x", 1, -1));
        assertThrows(InvalidItemException.class, () -> CartItems.create("toy", "Ball", 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new ShoppingCart().add(null));
    }

    @Test
    void factoryBuildsTheRightRecord() {
        assertInstanceOf(Food.class, CartItems.create("food", "Tea", 300, 100));
        assertEquals(new Book("Dune", 1999, 400), CartItems.create("book", "Dune", 1999, 400));
    }

    @Test
    void taxOnTheLargestPriceDoesNotOverflow() {
        // price * 18 would wrap around to a wrong, possibly negative tax.
        TaxVisitor tax = new TaxVisitor();
        new Electronics("Yacht", Long.MAX_VALUE, 0).accept(tax);
        assertEquals(List.of(1_660_206_966_633_859_645L), tax.perItemCents());
    }
}
