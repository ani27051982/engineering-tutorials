package structural.flyweight;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Creates each distinct {@link TreeType} once and hands out the same object
 * afterwards.
 *
 * @author Animesh Kumar Dubey
 */
public final class TreeFactory {

    /**
     * The cache key keeps the three fields apart. A concatenated string key would merge
     * {@code ("ab", "c", "d")} and {@code ("a", "bc", "d")} into one type.
     */
    private record Key(String name, String color, String texture) {
    }

    /** Insertion-ordered so {@link #types()} lists types in creation order. */
    private final Map<Key, TreeType> types = new LinkedHashMap<>();

    /** Creates a factory with an empty cache. */
    public TreeFactory() {
        // empty cache
    }

    /**
     * Returns the shared type for a combination of fields, creating it on first use.
     *
     * @param name kind of tree, not blank
     * @param color color, not blank
     * @param texture texture, not blank
     * @return the one {@code TreeType} for these fields
     * @throws IllegalArgumentException if a field is null or blank; checked before the cache is
     *     touched, so a rejected call leaves no type behind
     */
    public TreeType getTreeType(String name, String color, String texture) {
        requireField("name", name);
        requireField("color", color);
        requireField("texture", texture);
        return types.computeIfAbsent(new Key(name, color, texture), k -> new TreeType(name, color, texture));
    }

    /**
     * How many distinct types this factory has created.
     *
     * @return number of cached types
     */
    public int typeCount() {
        return types.size();
    }

    /**
     * The created types.
     *
     * @return the types in creation order (a copy)
     */
    public List<TreeType> types() {
        return new ArrayList<>(types.values());
    }

    private static void requireField(String field, String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("tree " + field + " must not be blank");
        }
    }
}
