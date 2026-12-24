package com.tutorials.changelog.cache;

/**
 * One invalidation: "forget everything about this key that is older than this version".
 *
 * @param key     cache key
 * @param version commit version of the change that made the key old
 * @author Animesh Kumar Dubey
 */
public record Delete(String key, long version) {
}
