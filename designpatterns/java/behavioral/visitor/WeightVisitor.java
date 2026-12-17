package behavioral.visitor;

/**
 * Total weight of the cart: the operation "added later". It needed no change to {@link Book},
 * {@link Electronics} or {@link Food}, which is the point of the Visitor pattern.
 *
 * @author Animesh Kumar Dubey
 */
public final class WeightVisitor implements CartVisitor {

    private long grams;

    /** Creates a visitor at 0 g. */
    public WeightVisitor() {
        // empty
    }

    @Override
    public void visitBook(Book book) {
        grams += book.weightGrams();
    }

    @Override
    public void visitElectronics(Electronics item) {
        grams += item.weightGrams();
    }

    @Override
    public void visitFood(Food item) {
        grams += item.weightGrams();
    }

    /**
     * Weight of everything visited.
     *
     * @return grams
     */
    public long totalGrams() {
        return grams;
    }
}
