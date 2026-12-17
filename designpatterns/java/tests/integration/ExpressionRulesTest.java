package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import behavioral.interpreter.Expression;
import behavioral.interpreter.ExpressionSyntaxException;
import behavioral.interpreter.Parser;
import behavioral.strategy.BulkDiscount;
import behavioral.strategy.Checkout;
import behavioral.strategy.PercentageDiscount;
import behavioral.strategy.PricingStrategy;
import behavioral.visitor.Book;
import behavioral.visitor.CartItem;
import behavioral.visitor.CartVisitor;
import behavioral.visitor.Electronics;
import behavioral.visitor.Food;
import behavioral.visitor.ShippingVisitor;
import behavioral.visitor.ShoppingCart;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Interpreter expressions as Strategy pricing rules and inside a new Visitor:
 * {@code ExpressionPricing} adapts a parsed rule over {@code unit} and {@code qty} to the strategy
 * lesson's {@link PricingStrategy}; {@code ExpressionShippingVisitor} is a new cart operation whose
 * per-kind rules are expressions over {@code price} and {@code weight}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ExpressionRulesTest {

    /** A pricing strategy whose formula is text, parsed once and evaluated per order line. */
    private static final class ExpressionPricing implements PricingStrategy {
        private final Expression rule;

        ExpressionPricing(String rule) {
            this.rule = Parser.parse(rule);
        }

        @Override
        public long totalCents(long unitPriceCents, int quantity) {
            return rule.evaluate(Map.of("unit", unitPriceCents, "qty", (long) quantity));
        }
    }

    /** Shipping from per-kind expression rules; no item class changes. */
    private static final class ExpressionShippingVisitor implements CartVisitor {
        private final Map<String, Expression> rules = new HashMap<>();
        final List<Long> perItem = new ArrayList<>();

        ExpressionShippingVisitor(Map<String, String> rules) {
            rules.forEach((kind, rule) -> this.rules.put(kind, Parser.parse(rule)));
        }

        private void charge(String kind, CartItem item) {
            perItem.add(rules.get(kind).evaluate(Map.of("price", item.priceCents(), "weight", item.weightGrams())));
        }

        @Override
        public void visitBook(Book book) {
            charge("book", book);
        }

        @Override
        public void visitElectronics(Electronics item) {
            charge("electronics", item);
        }

        @Override
        public void visitFood(Food item) {
            charge("food", item);
        }
    }

    @Test
    void expressionRuleIsADropInPricingStrategy() {
        Checkout checkout = new Checkout(new ExpressionPricing("unit * qty - qty / 10 * unit"));
        assertEquals(23000, checkout.total(1000, 25)); // 25 units, every tenth free
        assertEquals(9000, checkout.total(1000, 9));
        checkout.setStrategy(new PercentageDiscount(10));
        assertEquals(22500, checkout.total(1000, 25));
    }

    @Test
    void expressionMatchesTheBuiltInBulkStrategyAboveTheThreshold() {
        PricingStrategy asText = new ExpressionPricing("(unit - 100) * qty");
        for (int qty : new int[] {10, 11, 50}) {
            assertEquals(new Checkout(new BulkDiscount(10, 100)).total(1000, qty), new Checkout(asText).total(1000, qty));
        }
    }

    @Test
    void aBadRuleIsRejectedWhenItIsLoadedNotAtCheckout() {
        assertThrows(ExpressionSyntaxException.class, () -> new ExpressionPricing("unit * * qty"));
    }

    @Test
    void shippingRulesAsExpressionsInANewVisitor() {
        ShoppingCart cart = new ShoppingCart().add(new Book("Dune", 1999, 400))
                .add(new Electronics("Headphones", 4999, 250)).add(new Food("Coffee beans", 1250, 1000));
        ExpressionShippingVisitor promo = new ExpressionShippingVisitor(Map.of("book", "199 + weight / 1000 * 100",
                "electronics", "price / 100 + 300", "food", "weight / 100 * 30"));
        ShippingVisitor standard = new ShippingVisitor();
        cart.accept(promo);
        cart.accept(standard);
        assertEquals(List.of(199L, 349L, 300L), promo.perItem);
        assertEquals(List.of(199L, 599L, 250L), standard.perItemCents());
        assertEquals(-200, promo.perItem.stream().mapToLong(Long::longValue).sum() - standard.totalCents());
    }
}
