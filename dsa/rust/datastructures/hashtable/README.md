# Hash tables (Rust)

Two hash tables from `i64` keys to values, one file each:

| Variant | File | Type |
|---|---|---|
| Separate chaining | [`chaining.rs`](chaining.rs) | `ChainingHashTable<V>` |
| Open addressing, linear probing | [`linearprobing.rs`](linearprobing.rs) | `LinearProbingHashTable<V>` |

Shared rules (bucket function, capacity, load factor) are in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `hashtable`.

```bash
cd dsa/rust
cargo run --example hashtable    # or: make run EXAMPLE=hashtable
```

## What it is

A map that finds a key in O(1) expected time. A **hash function** turns the key into a bucket
index, so a lookup jumps straight to the right place instead of searching. Two keys can land in the
same bucket: a **collision**. The two variants are the two classic ways to cope with it.

## How it works

Shared by both:

1. `bucket(key, capacity) = key` **floored** modulo `capacity` (identity hash), so
   `bucket(-1, 8) == 7`. In Rust that is `key.rem_euclid(capacity)`; `%` would give −1.
2. Capacity starts at 8. Before storing a **new** key, if `4 * (count + 1) > 3 * capacity` (load
   factor above 3/4, checked in integers), the capacity doubles and every entry is re-bucketed.
   Updating an existing key never resizes. The table never shrinks.

Separate chaining:

3. Each bucket is a `Vec` of `(key, value)`. `put`/`get`/`remove` scan only the key's chain.
4. A new key is appended to the end of its chain (after a possible resize).

Linear probing:

3. One entry per slot. A key starts at its bucket and walks `+1, +2, ...` (wrapping) until it finds
   itself or an **empty** slot.
4. `remove` writes a **tombstone**, never an empty slot: with 1, 9, 17 in slots 1, 2, 3, emptying
   slot 2 would make `get(17)` stop there and miss. Lookups walk past tombstones.
5. `put` of a new key remembers the first tombstone it passed. Tombstones count toward the load
   factor: if `4 * (count + tombstones + 1) > 3 * capacity` the table is rebuilt, at double size if
   the live keys alone need it, otherwise at the same size (just clearing tombstones). Otherwise
   the key goes into the first tombstone passed, or the empty slot that ended the probe. A quarter
   of the slots therefore always stays empty and every probe ends.

## Complexity

| Operation | Expected | Worst case |
|---|---|---|
| `put`, `get`, `contains`, `remove` | O(1) | O(n) (everything in one bucket / one cluster) |
| `put` that resizes or rebuilds | O(n), amortised O(1) | |
| `keys`, `items` (sorted) | O(n log n) | |
| space | O(capacity) | |

## When to use it

Counting, de-duplicating, caching, indexing records by id: whenever you look things up by key and
do not need them in order. In real Rust code use `std::collections::HashMap` (open addressing with
SIMD-accelerated probing and a hash that resists collision attacks). Use a balanced tree or
`BTreeMap` instead when you need keys in order, range queries, or a hard worst-case bound.

Chaining vs probing: chaining tolerates high load and simple deletes; probing keeps everything in
one array (cache-friendly) but needs tombstones and a lower load factor.

## API

| Fixture name | Rust | Returns |
|---|---|---|
| `put(k, v)` | `put(k, v)` | `bool`: `true` if the key was new |
| `get(k)` | `get(k)` | `Option<&V>` (fixtures: missing key is `"error"`) |
| `contains(k)` / `remove(k)` | same | `bool` |
| `size()` / `is_empty()` / `capacity()` | `len()` / same / same | |
| `keys()` / `items()` | same | sorted `Vec<i64>` / `Vec<(i64, V)>` |

Also `new()`, `Default` and `FromIterator<(i64, V)>`; the free function `bucket(key, capacity)`.

## Usage

```rust
use dsa::datastructures::hashtable::linearprobing::LinearProbingHashTable;

let mut ages = LinearProbingHashTable::new();
ages.put(1, 34);
ages.put(9, 27); // collides with 1 at capacity 8, goes to the next slot
assert!(!ages.put(1, 35)); // update
assert_eq!(ages.get(1), Some(&35));
assert!(ages.remove(1)); // leaves a tombstone
assert_eq!(ages.get(9), Some(&27)); // still found past it
assert_eq!(ages.items(), vec![(9, 27)]);
```

## Common mistakes

* Emptying a slot on remove in a probing table (`probing_remove_leaves_tombstone_not_empty`).
* Ignoring tombstones in the load factor, so churn fills the table and a miss loops forever
  (`probing_tombstones_count_toward_load_factor`).
* Truncating `%` for negative keys (`hash_negative_keys_use_floored_modulo`).
* Counting an update as a new entry, or resizing on it (`hash_update_does_not_grow_or_double_count`).
* Re-bucketing with the old capacity after a resize, or forgetting to recompute the bucket.
* Iterating a hash table and expecting an order: this lesson sorts `keys()` and `items()` instead.

## Related lessons

[Dynamic array](../array/README.md) (the same doubling idea), [linked list](../linkedlist/README.md)
(chains), [balanced trees](../balancedtree/README.md) (ordered maps with worst-case O(log n)),
[trie](../trie/README.md) (string keys with prefix queries).
