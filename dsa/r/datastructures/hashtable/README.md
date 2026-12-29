# Hash tables (R)

| Variant | File | Class |
|---|---|---|
| Separate chaining | [`chaining_hash_table.R`](chaining_hash_table.R) | `ChainingHashTable` |
| Open addressing, linear probing | [`linear_probing_hash_table.R`](linear_probing_hash_table.R) | `LinearProbingHashTable` |
| Shared pieces (bucket function, key check, errors) | [`hash_table_common.R`](hash_table_common.R) | functions `ds_hash_*` |

## Concept
A hash table maps keys to values in O(1) expected time. A **hash function**
turns the key into a number and `bucket = hash mod capacity` picks a slot in
an array. Two keys that land in the same bucket **collide**, and the two
variants differ only in how they handle that:

* **Separate chaining**: every bucket holds a small list (a *chain*) of the
  entries that hash there. Lookups scan one chain.
* **Open addressing with linear probing**: entries live directly in the slot
  array. A key whose home slot is taken goes to the next slot, then the next,
  wrapping around: the *probe sequence* `b, b+1, b+2, ... (mod capacity)`.

Keys here are whole numbers and the hash is the key itself, so collisions are
easy to see: at capacity 8 the keys 1, 9, 17 and −7 all land in bucket 1.
The modulo is **floored** (result in `[0, capacity)`), so key −1 goes to
bucket 7. R's `%%` already floors; C-family `%` would give −1.

## How it works
**Load factor and resizing (both variants).** The load factor is
`size / capacity`, the average chain length. It is kept at most 3/4,
compared in integers: before storing a NEW key, if `4 * (size + 1) > 3 * capacity`
the capacity doubles (starting from 8) and every entry is re-inserted, since
its bucket depends on the capacity. Updating an existing key never resizes.
Tables never shrink.

**Chaining, `put(k, v)`**
1. Scan chain `bucket(k)`; if `k` is there, replace its value, return `FALSE`.
2. Grow if the new key would push the load factor past 3/4.
3. Append `(k, v)` to the end of chain `bucket(k)`; return `TRUE`.

**Linear probing.** A slot is EMPTY, LIVE or a **TOMBSTONE**. Lookups walk the
probe sequence until the key or an EMPTY slot ("the key would be here").
`remove` must therefore leave a TOMBSTONE, not an EMPTY slot: emptying the
middle of the cluster 1, 9, 17 would make 17 unreachable. `put(k, v)`:
1. Probe until EMPTY or `k`, remembering the first tombstone; found `k` →
   update, return `FALSE`.
2. If `4 * (size + tombstones + 1) > 3 * capacity`, rebuild: double if
   `4 * (size + 1) > 3 * capacity`, otherwise keep the capacity and just
   drop the tombstones; then store `k` in the first EMPTY slot of its probe.
3. Otherwise reuse the first tombstone seen, or the EMPTY slot that ended the probe.

Counting tombstones in step 2 guarantees at least a quarter of the slots are
EMPTY, so every probe terminates. With these rules both tables always have
the same capacity after the same operations. It depends on the largest number
of live keys so far, because nothing shrinks.

## Complexity
| Operation | Expected | Worst case |
|---|---|---|
| `put`, `get`, `contains`, `remove` | O(1) | O(n) (every key collides) |
| a `put` that resizes | O(n), amortised O(1) | |
| `size`, `is_empty`, `capacity` | O(1) | |
| `keys`, `items` | O(n log n) (they sort) | |

Chaining uses extra memory for the chains; probing keeps everything in one
array (better locality) but degrades faster as the table fills.

## When to use / when not
* Use a hash table for membership tests, counting, caching, de-duplication,
  joins: anything keyed by exact equality.
* Not when you need keys in order (use a [balanced tree](../balancedtree/README.md))
  or range queries. In everyday R, `new.env(hash = TRUE)` or a named vector
  plays this role; an integration test checks both tables against an environment.

## API (both classes)
| Method | Returns |
|---|---|
| `put(k, v)` | `TRUE` if `k` was new, `FALSE` if its value was replaced |
| `get(k)` | the value; `tutorial_key_error` if `k` is absent |
| `contains(k)` | `TRUE`/`FALSE` |
| `remove(k)` | `TRUE` if removed, `FALSE` if absent |
| `size()`, `is_empty()`, `capacity()` | integer, logical, integer (8, 16, ...) |
| `keys()` | keys ascending (numeric vector) |
| `items()` | `list(list(k, v), ...)` ascending by key |

Keys must be single whole numbers (`tutorial_value_error` otherwise); values
can be anything, `NULL` included. `tutorial_key_error` is a new condition
class (it inherits `tutorial_error`), the counterpart of Python's `KeyError`.

## Usage
```r
source("load_all.R")
t <- LinearProbingHashTable$new()
for (k in c(1, 9, 17)) t$put(k, k * 10)   # one cluster: slots 1, 2, 3
t$remove(9)                               # slot 2 becomes a tombstone
t$get(17)                                 # 170: the probe walks past it
t$put(17, 0)                              # FALSE: update
t$items()                                 # list(list(1, 10), list(17, 0))
h <- ChainingHashTable$new()
for (k in 1:7) h$put(k, k)
h$capacity()                              # 16: the 7th key passed 3/4 of 8
```

## Common mistakes
* **Removing by emptying the slot** in open addressing: later keys of the
  same cluster become unreachable. Leave a tombstone.
* **Not counting tombstones** toward the load factor: put/remove churn fills
  the table with tombstones and a miss probes forever.
* **Truncating modulo** with negative keys (bucket −1).
* Counting an update as a new key (size grows, a resize happens for nothing).
* Forgetting to re-bucket every entry after growing: the bucket depends on the capacity.

## How to run
[`chaining_hash_table.R`](chaining_hash_table.R) ends with a demo that runs every part of this lesson (all the files above) on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript datastructures/hashtable/chaining_hash_table.R
```

## Related lessons
* [Trie](../trie/README.md) (a map keyed by strings, with prefix queries),
  [balanced trees](../balancedtree/README.md) (ordered maps).
* [Graph](../graph/README.md): adjacency lists are often hash maps of sets.
