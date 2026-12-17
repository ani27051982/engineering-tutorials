package structural.decorator;

/**
 * Base class for add-ons. A decorator <em>is a</em> {@link Beverage} and <em>has a</em>
 * {@link Beverage}: it forwards to the wrapped object and adds its own price and name. Because
 * the result is again a {@code Beverage}, decorators stack in any order and any number of times
 * ({@code new Whip(new Whip(new Espresso()))}).
 *
 * @author Animesh Kumar Dubey
 */
public abstract class AddonDecorator implements Beverage {

    private final Beverage inner;
    private final String name;
    private final int priceCents;

    /**
     * Wraps a beverage.
     *
     * @param inner the beverage being decorated, not null
     * @param name add-on name shown in the description
     * @param priceCents add-on price in cents
     * @throws IllegalArgumentException if {@code inner} is null
     */
    protected AddonDecorator(Beverage inner, String name, int priceCents) {
        if (inner == null) {
            throw new IllegalArgumentException("cannot decorate null");
        }
        this.inner = inner;
        this.name = name;
        this.priceCents = priceCents;
    }

    @Override
    public final int costCents() {
        return inner.costCents() + priceCents;
    }

    @Override
    public final String description() {
        return inner.description() + ", " + name;
    }
}
