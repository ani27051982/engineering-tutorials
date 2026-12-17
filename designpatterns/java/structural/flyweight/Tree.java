package structural.flyweight;

/**
 * A context object: only the extrinsic state (position) plus a reference to the shared type.
 *
 * @param x horizontal position
 * @param y vertical position
 * @param type the shared flyweight
 *
 * @author Animesh Kumar Dubey
 */
public record Tree(int x, int y, TreeType type) {

    /**
     * Draws this tree by handing its own position to the shared type.
     *
     * @return for example {@code Oak [green, rough] at (1, 2)}
     */
    public String draw() {
        return type.draw(x, y);
    }
}
