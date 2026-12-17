package creational.abstractfactory;

/**
 * Abstract product B of the widget kit: a labelled checkbox of one theme.
 *
 * @author Animesh Kumar Dubey
 */
public interface Checkbox {

    /**
     * The family this checkbox belongs to.
     *
     * @return {@code "light"} or {@code "dark"}
     */
    String theme();

    /**
     * The label, exactly as it was given.
     *
     * @return the label
     */
    String label();

    /**
     * Whether the box is ticked.
     *
     * @return true when ticked
     */
    boolean isChecked();

    /** Ticks an unticked box or unticks a ticked one. */
    void toggle();

    /**
     * Text rendering of the widget: {@code x} marks a ticked box, {@code _} an empty one.
     *
     * @return for example {@code [Dark Checkbox: x Remember me]}
     */
    String render();
}
