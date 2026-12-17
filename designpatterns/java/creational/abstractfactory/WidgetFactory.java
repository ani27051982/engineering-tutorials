package creational.abstractfactory;

/**
 * The abstract factory: one creation method per product of a family.
 *
 * <p>Every product a factory returns has the factory's {@link #theme()}. A client that receives
 * one factory and creates all its widgets through it can therefore never mix themes, and it never
 * names a concrete class such as {@link LightButton}.
 *
 * @author Animesh Kumar Dubey
 */
public interface WidgetFactory {

    /**
     * The theme of every product this factory makes.
     *
     * @return {@code "light"} or {@code "dark"}
     */
    String theme();

    /**
     * Creates a button of this factory's theme.
     *
     * @param label the label, not blank, kept verbatim
     * @return a new button
     * @throws IllegalArgumentException if the label is blank
     */
    Button createButton(String label);

    /**
     * Creates a checkbox of this factory's theme.
     *
     * @param label the label, not blank, kept verbatim
     * @param checked whether it starts ticked
     * @return a new checkbox
     * @throws IllegalArgumentException if the label is blank
     */
    Checkbox createCheckbox(String label, boolean checked);
}
