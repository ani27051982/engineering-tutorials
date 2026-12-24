package com.tutorials.changelog.db;

/**
 * One row of the {@code items} table.
 *
 * @param id       primary key
 * @param category the category the item is listed under
 * @param value    the item's data
 * @author Animesh Kumar Dubey
 */
public record Row(String id, String category, String value) {
}
