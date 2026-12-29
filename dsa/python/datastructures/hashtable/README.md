# Hash tables (`ChainingHashTable`, `LinearProbingHashTable`)

## What it is
A hash table maps keys to values with O(1) expected `put`, `get` and `remove`.
It turns a key into an array index, its **bucket**, so a lookup touches one
bucket instead of searching every entry. Python's `dict` and `set` are hash
tables; this lesson builds two of them by hand for integer keys.

Two keys can land in the same bucket: a **collision**. The two classic answers
are the two classes here:

* **Separate chaining** (`chaining_hash_table.py`): every bucket holds a small list
  of entries; colliding keys simply share the list.
* **Open addressing with linear probing** (`linear_probing_hash_table.py`): all
  entries live in the array itself; a key whose home slot is taken tries the
  next slot, and the next, wrapping around.

## How it works
Bucket function, shared by both: `bucket(key, capacity) = key mod capacity` with
a **floored** modulo, so `bucket(-1, 8) == 7`. The identity hash is deliberate: it
makes collisions predictable (1, 9, 17 and -7 all collide at capacity 8), so the
tests can build them on purpose.

Both tables start with **8** slots and keep the **load factor** (entries per slot)
at most **3/4**, checked in integers: `4 * (size + 1) > 3 * capacity` means "grow".

**Chaining, step by step**
1. `put(k, v)`: scan the chain of `bucket(k)`. Found `k`: replace the value, return `False` (an update never resizes).
2. New key: if one more entry would break the load factor, double the capacity and
   re-bucket every entry (every `key mod capacity` changes!). Then append the entry to its chain; return `True`.
3. `get`/`contains`/`remove`: scan one chain.

**Linear probing, step by step**
1. A slot is EMPTY, a TOMBSTONE, or an entry. The probe sequence of `k` is `bucket(k), +1, +2, ...` (mod capacity).
2. `get`/`contains`/`remove` follow it, walk past tombstones and stop at the first EMPTY slot (an insert would have used it).
3. `remove` writes a **TOMBSTONE**, never EMPTY: an EMPTY slot in the middle of a
   cluster would cut the probe sequence of every key stored after it.
4. `put` probes until EMPTY or `k`, remembering the first tombstone. Found `k`: update.
   New key: if `4 * (size + tombstones + 1) > 3 * capacity`, **rebuild** (re-insert the
   live entries into a clean array, doubling only if the live keys need it, otherwise
   keeping the capacity and just clearing tombstones), then place the key. Otherwise
   reuse the first tombstone seen, or the EMPTY slot that ended the probe.

Tombstones count toward the load factor, so at least a quarter of the slots stay
EMPTY and every probe terminates. The capacity depends only on the largest number of
live keys so far (it never shrinks), so after the same operations both tables report the
same capacity.

```
capacity 8, keys 1, 9, 17 (all bucket 1), then remove(9)
chaining:  bucket 1 -> [1] -> [17]
probing:   slot 1: 1 | slot 2: TOMBSTONE | slot 3: 17      get(17) walks past the tombstone
```

## Complexity
| Operation | Expected | Worst case |
|---|---|---|
| `put`, `get`, `contains`, `remove` | O(1) | O(n) (all keys in one chain / cluster) |
| resize / rebuild | O(n), amortised O(1) per `put` | |
| `keys`, `items` (sorted) | O(n log n) | |
| space | O(capacity) | |

## API (both classes)
| Method | Returns | Errors |
|---|---|---|
| `put(k, v)` | `True` if `k` was new, `False` if its value was replaced | |
| `get(k)` | value | `KeyError` if absent (like `dict[k]`) |
| `contains(k)`, `remove(k)` | `bool` | |
| `size()`, `is_empty()`, `capacity()` | | |
| `keys()` | keys ascending | |
| `items()` | `[[k, v], ...]` sorted by key | |
| `tombstones()` | probing only: tombstone count (teaching helper) | |

## When to use it
* Any "look up by key" problem: caches, counting, de-duplication, indexes, memo tables.
* Chaining is simple and degrades gracefully at high load; probing is cache-friendly
  (one flat array) and is what CPython's `dict` uses (with a smarter probe sequence).
* Not when you need keys in order, range queries or "next larger key": use a balanced
  tree ([balancedtree](../balancedtree/README.md)) instead. In real Python, use `dict`.

## Usage
```python
from datastructures.hashtable import ChainingHashTable, LinearProbingHashTable

for table in (ChainingHashTable(), LinearProbingHashTable()):
    table.put(1, "one")
    table.put(9, "nine")      # collides with 1 at capacity 8
    table.put(-7, "minus")    # -7 mod 8 == 1: collides too
    assert table.put(9, "NINE") is False
    assert table.remove(1) and table.get(9) == "NINE"
    assert table.keys() == [-7, 9] and table.capacity() == 8
```

## Common mistakes
* Truncating modulo for negative keys: in C/Java/JS/Go `-1 % 8 == -1`, an invalid index.
  Use `((k % m) + m) % m`.
* Probing: deleting by writing EMPTY, which hides every key later in the cluster.
* Probing: not counting tombstones toward the load factor; churn fills the table with
  tombstones and a miss probes forever.
* Forgetting to re-hash every key on resize (the bucket depends on the capacity).
* Growing (or counting) on an update of an existing key.

## How to run
Run the demo in `main()` at the end of `chaining_hash_table.py`; it prints each step of the lesson, the linear-probing table included. From the repo root:

```bash
cd dsa/python
python3 -m datastructures.hashtable.chaining_hash_table
```

## Related lessons
[array](../array/README.md) (growth by doubling), [linkedlist](../linkedlist/README.md)
(chains), [balancedtree](../balancedtree/README.md) (ordered maps), [trie](../trie/README.md) (string keys).
