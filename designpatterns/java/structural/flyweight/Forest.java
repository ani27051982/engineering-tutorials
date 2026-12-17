package structural.flyweight;

import java.util.ArrayList;
import java.util.List;

/**
 * The client of the Flyweight lesson: plants trees whose types come from a
 * {@link TreeFactory}.
 *
 * @author Animesh Kumar Dubey
 */
public final class Forest {

    /** Bytes for the two coordinates a tree stores (8 each). */
    public static final int COORDINATE_BYTES = 16;
    /** Bytes for a tree's reference to its shared type. */
    public static final int REFERENCE_BYTES = 8;

    private final TreeFactory factory;
    private final List<Tree> trees = new ArrayList<>();

    /** Creates an empty forest with its own factory. */
    public Forest() {
        this(new TreeFactory());
    }

    /**
     * Creates an empty forest that gets its types from {@code factory}, which other forests may
     * share; types are then shared across forests too.
     *
     * @param factory the factory to use, not null
     */
    public Forest(TreeFactory factory) {
        this.factory = factory;
    }

    /**
     * The factory this forest gets its types from.
     *
     * @return the factory
     */
    public TreeFactory factory() {
        return factory;
    }

    /**
     * Plants a tree.
     *
     * @param x horizontal position
     * @param y vertical position
     * @param name kind of tree, not blank
     * @param color color, not blank
     * @param texture texture, not blank
     * @return the planted tree
     * @throws IllegalArgumentException if a field is blank; nothing is planted
     */
    public Tree plantTree(int x, int y, String name, String color, String texture) {
        Tree tree = new Tree(x, y, factory.getTreeType(name, color, texture));
        trees.add(tree);
        return tree;
    }

    /**
     * Number of trees planted.
     *
     * @return tree count
     */
    public int treeCount() {
        return trees.size();
    }

    /**
     * Number of distinct types in the factory (with a shared factory, every forest's types).
     *
     * @return type count
     */
    public int typeCount() {
        return factory.typeCount();
    }

    /**
     * Draws every tree.
     *
     * @return one line per tree, in planting order
     */
    public List<String> draw() {
        return trees.stream().map(Tree::draw).toList();
    }

    /**
     * Compares the cost model with and without sharing.
     *
     * @return the estimate for the trees planted so far
     */
    public MemoryEstimate memoryEstimate() {
        long shared = 0;
        for (TreeType type : factory.types()) {
            shared += type.intrinsicBytes();
        }
        long without = 0;
        for (Tree tree : trees) {
            without += COORDINATE_BYTES + tree.type().intrinsicBytes();
        }
        return new MemoryEstimate((long) trees.size() * (COORDINATE_BYTES + REFERENCE_BYTES) + shared, without);
    }
}
