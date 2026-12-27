package behavioral.visitor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Tax per item: book 0 %, electronics 18 %, food 5 % of the price, rounded half up per item with
 * integer maths. Rounding each item (not the sum) is what a till does: two 10-cent food items pay
 * 1 + 1 cents of tax, not round(0.5 + 0.5) = 1.
 *
 * @author Animesh Kumar Dubey
 */
public final class TaxVisitor implements CartVisitor {

    /** Tax rate in percent by kind name, as in {@code visitor.json}. */
    public static final Map<String, Integer> TAX_PERCENT = Map.of("book", 0, "electronics", 18, "food", 5);

    private final List<Long> amounts = new ArrayList<>();

    /** Creates a visitor that has seen no items yet. */
    public TaxVisitor() {
        // empty
    }

    // Adding 50 before the integer division turns truncation into "round half up". Whole hundreds
    // of cents are taxed apart: priceCents * 18 would overflow for the largest prices.
    private void charge(CartItem item, String kind) {
        long rate = TAX_PERCENT.get(kind);
        long price = item.priceCents();
        amounts.add(price / 100 * rate + (price % 100 * rate + 50) / 100);
    }

    @Override
    public void visitBook(Book book) {
        charge(book, "book");
    }

    @Override
    public void visitElectronics(Electronics item) {
        charge(item, "electronics");
    }

    @Override
    public void visitFood(Food item) {
        charge(item, "food");
    }

    /**
     * The tax of each visited item, in visit order.
     *
     * @return an unmodifiable copy
     */
    public List<Long> perItemCents() {
        return List.copyOf(amounts);
    }

    /**
     * The sum of the already rounded item taxes.
     *
     * @return total tax in cents
     */
    public long totalCents() {
        return amounts.stream().mapToLong(Long::longValue).sum();
    }
}
