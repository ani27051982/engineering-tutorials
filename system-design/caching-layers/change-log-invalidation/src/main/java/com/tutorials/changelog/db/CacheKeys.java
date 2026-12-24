package com.tutorials.changelog.db;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Which cache keys exist and which of them a row change makes old. One row can be part of
 * several cached values: here an item appears under its own key and in the list of its category.
 *
 * @author Animesh Kumar Dubey
 */
public final class CacheKeys {

    /** Prefix of a single item's key. */
    public static final String ITEM = "item:";
    /** Prefix of a category list's key. */
    public static final String CATEGORY = "category:";

    private CacheKeys() {
    }

    /**
     * @param id item id
     * @return its cache key
     */
    public static String item(String id) {
        return ITEM + id;
    }

    /**
     * @param category category name
     * @return the cache key of the category's list
     */
    public static String category(String category) {
        return CATEGORY + category;
    }

    /**
     * The keys a change makes old. Both row images are needed: when an item moves from one
     * category to another, the list it left is as old as the list it joined.
     *
     * @param change a committed change
     * @return the keys, the item first
     */
    public static Set<String> of(Change change) {
        Set<String> keys = new LinkedHashSet<>();
        for (Row row : new Row[] {change.before(), change.after()}) {
            if (row != null) {
                keys.add(item(row.id()));
                keys.add(category(row.category()));
            }
        }
        return keys;
    }
}
