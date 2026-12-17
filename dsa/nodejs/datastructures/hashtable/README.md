# Hash tables (`ChainingHashTable`, `LinearProbingHashTable`)

A hash table maps keys to values with O(1) expected `put`, `get` and `remove`.
It turns the key into an array index (its **bucket**) and stores the entry
there. Two different keys can land in the same bucket (a **collision**); the
two classic ways to handle that are this lesson's two classes.

| File | Class | Collision strategy |
|---|---|---|
| [`chaining-hash-table.js`](chaining-hash-table.js) | `ChainingHashTable` | separate chaining: every bucket holds a list of entries |
| [`linear-probing-hash-table.js`](linear-probing-hash-table.js) | `LinearProbingHashTable` | open addressing: try the next slot, then the next... |
| [`hash-bucket.js`](hash-bucket.js) | `hashBucketIndex`, `INITIAL_HASH_TABLE_CAPACITY` | bucket function and sizing policy shared by both |

Keys are integers and the hash is the identity, so the bucket is
`key mod capacity` with a **floored** modulo (`hashBucketIndex(-1, 8) === 7`).
This keeps collisions easy to follow: 1, 9, 17 and -7 all live in bucket 1 of
an 8-bucket table.

## How it works

**Sizing (both tables).** Capacity starts at 8. Before storing a NEW key, if
`4 * (size + 1) > 3 * capacity` (load factor above 3/4) the capacity doubles
and every entry is re-bucketed, because its bucket depends on the capacity.
Updating an existing key never resizes; nothing ever shrinks.

**Separate chaining.**
1. `put(k, v)`: scan chain `bucket(k)`; if `k` is there, replace the value and return `false`.
2. Otherwise grow if needed, then append `[k, v]` at the end of its chain and return `true`.
3. `get` / `contains` / `remove` scan one chain.

```
capacity 8, keys 1, 9, 17, 4
bucket 0: []
bucket 1: [1] -> [9] -> [17]
bucket 4: [4]
```

**Linear probing.** No chains: each slot holds at most one entry, or is EMPTY,
or is a TOMBSTONE (an entry that was removed).
1. A lookup walks `bucket(k), +1, +2, ...` (wrapping round) until it finds `k`
   or meets an EMPTY slot, which proves `k` is absent.
2. `remove` writes a TOMBSTONE, never EMPTY. An EMPTY hole would cut the probe
   path of every key stored after it in the same cluster.
3. `put` of a new key remembers the first tombstone it walked past and reuses
   it. Tombstones count toward the load factor; when `4 * (size + tombstones + 1) > 3 * capacity`
   the table is rebuilt (doubling only if the live keys need it, otherwise at
   the same capacity just to clear the tombstones). So at least a quarter of
   the slots are always EMPTY and every probe terminates.

```
capacity 8, put 1, 9, 17 (all hash to 1), then remove 9
slot:  0   1    2     3    4 ...
      [ ] [1] [TOMB] [17] [ ]        get(17): 1 -> TOMB (walk past) -> 17 found
```

## Complexity

| Operation | Expected | Worst case |
|---|---|---|
| `put`, `get`, `contains`, `remove` | O(1) | O(n): every key in one chain / one cluster |
| resize / rebuild (inside `put`) | O(n), amortized O(1) per `put` | |
| `size`, `isEmpty`, `capacity` | O(1) | |
| `keys`, `items` | O(n log n) (sorted for a deterministic answer) | |
| Space | O(capacity + n) | |

## When to use it
- Any key → value lookup where order does not matter: caches, counting, deduplication, memoization.
- Chaining degrades gracefully at high load and makes deletes trivial; probing is
  cache-friendly (one flat array) and is what most fast hash maps use, but deletes need tombstones.
- Not when you need keys in order (use a balanced tree) or range queries.
- In real JavaScript code use the built-in `Map`; this lesson shows what it does inside.

## API (both classes)

| Method | Returns | Errors |
|---|---|---|
| `put(k, v)` | `true` if `k` was new, `false` if its value was replaced | `RangeError` if `k` is not an integer |
| `get(k)` | value | `RangeError` if `k` is absent |
| `contains(k)` | boolean | |
| `remove(k)` | `true` if removed, `false` if absent | |
| `size()`, `isEmpty()`, `capacity()` | number, boolean, number | |
| `keys()` | keys ascending | |
| `items()` | `[[k, v], ...]` sorted by key (copies) | |

## Usage

```js
import { ChainingHashTable, LinearProbingHashTable } from './index.js';

const ages = new LinearProbingHashTable();
ages.put(1, 'ada');   // true
ages.put(9, 'bob');   // true (collides with 1, goes to the next slot)
ages.put(1, 'ADA');   // false (update)
ages.remove(1);       // true, leaves a tombstone
ages.get(9);          // 'bob': the probe walks past the tombstone
ages.items();         // [[9, 'bob']]

const counts = new ChainingHashTable();
for (const x of [3, 1, 3, 3]) counts.put(x, counts.contains(x) ? counts.get(x) + 1 : 1);
counts.items();       // [[1, 1], [3, 3]]
```

## Common mistakes
- **`%` on negative keys.** In JavaScript `-1 % 8 === -1`; use `((k % m) + m) % m`.
- **Removing by emptying the slot** in open addressing: keys further along the cluster become unreachable.
- **Not counting tombstones** toward the load factor: churn fills the table with tombstones and a miss loops forever.
- **Growing (or bumping `size`) before checking whether the key already exists**: an update is not an insert.
- Forgetting to re-bucket on resize: an entry's bucket depends on the capacity.

## How to run
`chaining-hash-table.js` ends with a small `main()` demo that prints each step. It runs only
when the file is executed directly; importing it (as the tests and `index.js` do) prints
nothing. The same demo also exercises `LinearProbingHashTable`.

```bash
cd dsa/nodejs
node datastructures/hashtable/chaining-hash-table.js
```

## Related lessons
- [`../array`](../array/README.md): the same doubling idea for amortized O(1) growth.
- [`../linkedlist`](../linkedlist/README.md): what a chain is.
- [`../balancedtree`](../balancedtree/README.md): the ordered alternative (O(log n), sorted keys).
- Regression bugs: `tests/regression/datastructures-hashtable-bugs.test.js`.
