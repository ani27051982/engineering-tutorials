# Hash table (`ChainingHashTable<K, V>`, `LinearProbingHashTable<K, V>`)

A hash table maps keys to values in O(1) expected time by turning each key into an array index
(its **bucket**). Two keys can land in the same bucket (a **collision**); the two classic ways to
cope are the two classes in this folder:

- **Separate chaining**: each bucket holds a small list (chain) of entries.
- **Open addressing with linear probing**: one flat array of slots; a key whose slot is taken
  tries the next slot, and the next, wrapping around.

Both use the same rules, so their capacities always agree:

- bucket = `Math.floorMod(key.hashCode(), capacity)`: for `Integer` keys `hashCode()` is the value
  itself, so 1, 9, 17 and -7 all collide at capacity 8. `floorMod` (not `%`) keeps negative keys
  in range: `-1 % 8 == -1`, `floorMod(-1, 8) == 7`.
- capacity starts at 8 and doubles before a new key would push the load above 3/4
  (`4 * (size + 1) > 3 * capacity`, integers only); it never shrinks.

## How it works
**Chaining**
1. `put(k, v)`: scan the chain of `bucket(k)`. Found: replace the value, return `false`.
2. New key: grow first if needed (re-bucket every entry: buckets in order 0..cap-1, each chain
   front to back), then append the entry at the end of its chain; return `true`.
3. `get`/`contains`/`remove`: scan one chain.

**Linear probing** (slots are EMPTY, TOMBSTONE or an entry)
1. A lookup walks `bucket(k), +1, +2, ...` and stops at the first EMPTY slot: the key cannot be
   further along. It walks *past* tombstones.
2. `remove` writes a TOMBSTONE, never EMPTY. An EMPTY hole in the middle of the cluster
   1, 9, 17 would make `get(17)` stop early and miss it.
3. `put` of a new key: if `4 * (size + tombstones + 1) > 3 * capacity`, rebuild (re-insert the
   live entries into a clean array) at double capacity if the live keys alone are too many,
   else at the same capacity (just clearing tombstones). Otherwise reuse the first tombstone seen
   on the probe path, or the EMPTY slot that ended it.

```
capacity 8, keys 1, 9, 17 (all hash to 1), then remove(9)
chaining:   bucket 1: [1] -> [9] -> [17]        becomes  [1] -> [17]
probing:    slot: 0   1   2   3   4 ...                  0   1   2    3
                  .   1   9   17  .                      .   1   ✝   17   (✝ = tombstone)
```

## Complexity
| Operation | Chaining | Linear probing |
|---|---|---|
| `put`, `get`, `contains`, `remove` | O(1) expected, O(n) worst | O(1) expected (load ≤ 3/4), O(n) worst |
| resize / rebuild | O(n + capacity), amortised O(1) per put | same |
| `keys`, `items` (sorted) | O(n log n) | O(capacity + n log n) |
| Space | O(n + capacity), one node per entry | O(capacity), no per-entry nodes |

## When to use which
- **Chaining** degrades gracefully when many keys collide and makes deletion trivial; it is what
  `java.util.HashMap` does (and it turns very long chains into trees).
- **Linear probing** has no pointers and walks consecutive memory, so it is very cache-friendly,
  but it needs a load-factor cap and tombstones, and clusters grow when the hash is poor.
- Not when you need ordered iteration or range queries: use a balanced tree
  ([balancedtree](../balancedtree/README.md), `TreeMap`). In production use `HashMap`.

## API (both classes)
| Method | Behaviour |
|---|---|
| `put(k, v)` | `true` if new, `false` if replaced |
| `get(k)` | value; `NoSuchElementException` if absent |
| `contains(k)`, `remove(k)` | `remove` returns `true` if it removed |
| `size()`, `isEmpty()`, `capacity()` | |
| `keys()`, `items()` | sorted by key (`items` gives `Entry(key, value)` records) |
| `emptySlots()` | probing only: EMPTY slot count (always ≥ capacity / 4) |

## Usage
```java
ChainingHashTable<Integer, String> t = new ChainingHashTable<>();
t.put(1, "one");
t.put(9, "nine");        // collides with 1 in bucket 1
t.put(1, "uno");         // false: replaced
t.get(9);                // "nine"
t.keys();                // [1, 9]
```

## Common mistakes
- Using `%` for the bucket: negative hash codes give negative indices.
- Probing: emptying a slot on `remove` (breaks lookups past it) or ignoring tombstones in the
  load factor (a table with no EMPTY slot makes a miss loop forever).
- Growing on every `put`, including updates of an existing key, or counting an update as a new key.
- Forgetting to re-bucket entries after a resize: each bucket depends on the capacity.
- Mutable keys: changing a key's fields after insertion changes its hash and loses it.

## How to run
`ChainingHashTable` has a `main` that demonstrates this lesson (it covers `LinearProbingHashTable`
too) and prints each step. From the repository root:
```bash
cd dsa/java
make run CLASS=datastructures.hashtable.ChainingHashTable
# or, without make:
mvn -q compile && java -cp target/classes datastructures.hashtable.ChainingHashTable
```

## Related lessons
[array](../array/README.md) (growth by doubling), [linkedlist](../linkedlist/README.md) (the
chains), [balancedtree](../balancedtree/README.md) (ordered maps), [trie](../trie/README.md)
(string keys).
