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

    /** Bytes the shared cost model counts for two coordinates (8 each; a Java {@code int} takes 4). */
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

    /**
     * Runnable demo of the Flyweight lesson: thousands of trees share a handful of {@code TreeType}
     * objects (name, color, texture), while each tree keeps only its own coordinates. Shows the
     * sharing, drawing and the memory estimate, plus a blank field being rejected.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=structural.flyweight.Forest}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Flyweight: Forest ==");
        Forest small = new Forest();
        small.plantTree(1, 2, "Oak", "green", "rough");
        small.plantTree(5, 7, "Oak", "green", "rough");
        small.plantTree(3, 3, "Birch", "white", "smooth");
        System.out.println("plant Oak(1,2), Oak(5,7), Birch(3,3) -> trees " + small.treeCount()
                + ", types " + small.typeCount());
        System.out.println("draw() -> " + small.draw());
        // Same intrinsic state -> the factory returns the very same TreeType object.
        TreeFactory factory = small.factory();
        System.out.println("getTreeType(Oak, green, rough) twice -> same object: "
                + (factory.getTreeType("Oak", "green", "rough") == factory.getTreeType("Oak", "green", "rough")));

        Forest big = new Forest();
        for (int x = 0; x < 1000; x++) {
            big.plantTree(x, x % 10, x % 2 == 0 ? "Oak" : "Pine", "green", "rough");
        }
        MemoryEstimate estimate = big.memoryEstimate();
        System.out.println("1000 trees of 2 kinds -> types " + big.typeCount() + ", estimate " + estimate
                + ", saved " + estimate.saved() + " bytes");
        try {
            factory.getTreeType("Maple", " ", "rough");
        } catch (IllegalArgumentException e) {
            System.out.println("getTreeType(Maple, blank color) -> error: " + e.getMessage()
                    + " (types still " + factory.typeCount() + ")");
        }
    }
}
