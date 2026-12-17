package behavioral.visitor;

import java.util.ArrayList;
import java.util.List;

/**
 * Shipping per item, by kind and weight:
 * <ul>
 *   <li>book: 199 up to 500 g, 399 above;</li>
 *   <li>electronics: 499 plus 100 per started kilogram;</li>
 *   <li>food: 25 per started 100 g, at least 150.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class ShippingVisitor implements CartVisitor {

    private final List<Long> amounts = new ArrayList<>();

    /** Creates a visitor that has seen no items yet. */
    public ShippingVisitor() {
        // empty
    }

    @Override
    public void visitBook(Book book) {
        amounts.add(book.weightGrams() <= 500 ? 199L : 399L);
    }

    @Override
    public void visitElectronics(Electronics item) {
        amounts.add(499 + 100 * Math.ceilDiv(item.weightGrams(), 1000));
    }

    @Override
    public void visitFood(Food item) {
        amounts.add(Math.max(150, 25 * Math.ceilDiv(item.weightGrams(), 100)));
    }

    /**
     * The shipping cost of each visited item, in visit order.
     *
     * @return an unmodifiable copy
     */
    public List<Long> perItemCents() {
        return List.copyOf(amounts);
    }

    /**
     * The sum of the item shipping costs.
     *
     * @return total shipping in cents
     */
    public long totalCents() {
        return amounts.stream().mapToLong(Long::longValue).sum();
    }
}
