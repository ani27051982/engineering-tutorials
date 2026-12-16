package datastructures.hashtable;

/**
 * One key/value pair as returned by {@code items()} of both hash tables. An immutable snapshot:
 * changing the table afterwards does not change it.
 *
 * @param key   the key
 * @param value the value stored under {@code key}
 * @param <K>   key type
 * @param <V>   value type
 */
public record Entry<K, V>(K key, V value) {
}
