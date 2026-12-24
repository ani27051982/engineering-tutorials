package com.tutorials.changelog.db;

/**
 * What a database read returned, with the commit version it was read at. Every change with a
 * version up to and including this one is in the value; no later one is. That is the fact the
 * cache needs to decide whether a fill is older than a delete.
 *
 * @param value   the value, null when there is nothing to show
 * @param version version of the last commit that the read could see
 * @author Animesh Kumar Dubey
 */
public record Snapshot(String value, long version) {
}
