package behavioral.visitor;

/**
 * One operation over the cart, with one method per item kind. A visitor accumulates its own result
 * while the cart walks it over the items, so the methods return nothing.
 *
 * <p>Adding an operation is adding an implementation of this interface; the item classes do not
 * change. Adding an item kind, on the other hand, adds a method here and to every visitor.
 *
 * @author Animesh Kumar Dubey
 */
public interface CartVisitor {

    /**
     * Handles a book.
     *
     * @param book the book
     */
    void visitBook(Book book);

    /**
     * Handles an electronics item.
     *
     * @param item the item
     */
    void visitElectronics(Electronics item);

    /**
     * Handles a food item.
     *
     * @param item the item
     */
    void visitFood(Food item);
}
