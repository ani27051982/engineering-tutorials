package structural.decorator;

/**
 * The component interface of the Decorator lesson: anything with a price and a
 * description.
 *
 * @author Animesh Kumar Dubey
 */
public interface Beverage {

    /**
     * Total price including every decoration.
     *
     * @return price in cents
     */
    int costCents();

    /**
     * Human-readable description, base first then add-ons in the order they were added.
     *
     * @return for example {@code "Espresso, Milk"}
     */
    String description();
}
