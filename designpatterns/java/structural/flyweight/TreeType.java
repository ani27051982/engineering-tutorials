package structural.flyweight;

/**
 * The flyweight: intrinsic state shared by every tree of one kind. Immutable on purpose, because
 * a change made through one tree would show up in every tree of that kind. Obtain instances from
 * {@link TreeFactory#getTreeType(String, String, String)}, never by constructing them yourself, or
 * nothing is shared.
 *
 * @author Animesh Kumar Dubey
 */
public final class TreeType {

    private final String name;
    private final String color;
    private final String texture;

    /**
     * Creates a type; only {@link TreeFactory} calls this, after validating the fields.
     *
     * @param name kind of tree
     * @param color color
     * @param texture bark texture
     */
    TreeType(String name, String color, String texture) {
        this.name = name;
        this.color = color;
        this.texture = texture;
    }

    /**
     * Kind of tree.
     *
     * @return for example {@code Oak}
     */
    public String name() {
        return name;
    }

    /**
     * Color of the tree.
     *
     * @return for example {@code green}
     */
    public String color() {
        return color;
    }

    /**
     * Bark texture.
     *
     * @return for example {@code rough}
     */
    public String texture() {
        return texture;
    }

    /**
     * Draws a tree of this type at a position supplied by the caller (the extrinsic state).
     *
     * @param x horizontal position
     * @param y vertical position
     * @return for example {@code Oak [green, rough] at (1, 2)}
     */
    public String draw(int x, int y) {
        return name + " [" + color + ", " + texture + "] at (" + x + ", " + y + ")";
    }

    /**
     * Size of the shared data in the lesson's cost model.
     *
     * @return the lengths of name, color and texture added up
     */
    public int intrinsicBytes() {
        return name.length() + color.length() + texture.length();
    }
}
