package structural.decorator;

/**
 * Add-on: Sugar, {@value #PRICE_CENTS} cents.
 *
 * @author Animesh Kumar Dubey
 */
public final class Sugar extends AddonDecorator {

    /** Price of the add-on in cents. */
    public static final int PRICE_CENTS = 20;

    /**
     * Adds sugar to a beverage.
     *
     * @param inner the beverage to decorate
     */
    public Sugar(Beverage inner) {
        super(inner, "Sugar", PRICE_CENTS);
    }
}
