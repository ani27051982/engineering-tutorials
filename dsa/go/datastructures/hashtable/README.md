# Hash tables (Go)

Package `tutorials/dsa/datastructures/hashtable`: `chaining.go`
(separate chaining), `linear_probing.go` (open addressing), `hashtable.go`
(shared hash function, constants and errors).

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./datastructures/hashtable/demo
```

## What it is

A hash table maps keys to values in O(1) expected time. A **hash function**
turns the key into a bucket index; the table stores the entry there. Two
keys landing in the same bucket is a **collision**, and the two classic
strategies differ only in how they handle it:

* **Separate chaining**: each bucket holds a list ("chain") of entries.
  A collision makes a chain longer.
* **Open addressing with linear probing**: every slot holds at most one
  entry. A colliding key takes the next free slot: `bucket`, `bucket+1`,
  `bucket+2`, ... wrapping round.

Both tables here map `int` keys to `int` values and share one policy, so
their answers (and even their capacities) always agree:

* hash: the identity, with a **floored** modulo:
  `bucket(key, cap) = ((key % cap) + cap) % cap`, so `bucket(-1, 8) == 7`;
* initial capacity 8, maximum load factor 3/4, compared in integers
  (`4*used > 3*cap`);
* the table doubles before a NEW key would exceed the load factor, and never
  shrinks.

The identity hash is a teaching choice: collisions are easy to build
(1, 9, 17 and -7 all land in bucket 1 of 8). Real tables, including Go's
`map`, use a randomly seeded hash so attackers cannot force collisions.

## How it works

Chaining, `Put(k, v)`:

1. Scan chain `bucket(k)`. Found `k`: update the value in place, return
   false (an update never resizes).
2. New key: if `4*(size+1) > 3*cap`, double the buckets and re-insert every
   entry (its bucket depends on the capacity).
3. Append the entry to the END of its chain, return true.

```
cap 8, keys 1, 9, 17, -7:   bucket 1: [1] -> [9] -> [17] -> [-7]
```

Linear probing, `Put(k, v)`:

1. Probe from `bucket(k)` until an EMPTY slot or `k`, remembering the first
   TOMBSTONE seen. Found `k`: update, return false.
2. New key: if `4*(size + tombstones + 1) > 3*cap`, rebuild (at double
   capacity if the live keys need it, otherwise at the same capacity, just
   to clear tombstones) and store `k` in its first EMPTY slot.
3. Otherwise reuse the first tombstone, or the EMPTY slot that ended the
   probe.

`Remove` leaves a **tombstone**, never an EMPTY slot: lookups stop at EMPTY,
so emptying the slot of 9 in the cluster `1, 9, 17` would hide 17.

```
slots: [ _ | 1 | 9 | 17 | _ ...]   Remove(9) ->  [ _ | 1 | † | 17 | _ ...]
Get(17): slot 1 (1, no) -> slot 2 († walk past) -> slot 3 (17, found)
```

## Complexity

| Operation | Expected | Worst case |
|---|---|---|
| `Put`, `Get`, `Contains`, `Remove` | O(1) | O(n) (every key collides) |
| resize / rebuild | O(n), amortised O(1) | |
| `Keys`, `Items` (sorted) | O(n log n) | |
| `Size`, `IsEmpty`, `Capacity` | O(1) | |

## When to use which

* **Chaining** is simple, degrades gracefully at high load and makes removal
  trivial. Each entry lives in a separate chain slice, so it uses more memory
  and is less cache-friendly.
* **Linear probing** keeps everything in one array (fast, cache-friendly) but
  suffers from clustering as the load grows and needs tombstones for removal.
* In real Go code use the built-in `map`. Reach for a hand-written table only
  for special needs (custom hashing, open addressing on a fixed memory
  budget) or to learn how `map` works.
* Do not use a hash table when you need ordered iteration or range queries:
  use a balanced tree (`datastructures/balancedtree`).

## API

```go
const InitialCapacity = 8
var ErrKeyNotFound
type Entry struct{ Key, Value int }

func NewChaining() *ChainingHashTable
func NewLinearProbing() *LinearProbingHashTable

// both types:
Put(key, value int) bool      // true if the key was new
Get(key int) (int, error)     // ErrKeyNotFound
Contains(key int) bool
Remove(key int) bool          // true if removed
Size() int
IsEmpty() bool
Capacity() int
Keys() []int                  // ascending, never nil
Items() []Entry               // sorted by key, never nil
```

## Usage

```go
h := hashtable.NewLinearProbing()
h.Put(1, 10)
h.Put(9, 90)  // collides with 1, goes to the next slot
h.Put(17, 170)
h.Remove(9)   // tombstone
v, _ := h.Get(17)
fmt.Println(v, h.Keys()) // 170 [1 17]
```

## Common mistakes

* **Truncating modulo for negative keys.** In Go `-1 % 8 == -1`, an
  out-of-range index. Use `((k % cap) + cap) % cap`.
* **Emptying a slot on removal** in open addressing: later keys of the same
  cluster become unreachable. Leave a tombstone.
* **Not counting tombstones toward the load factor.** Insert/remove churn can
  then fill every slot, and a lookup for a missing key probes forever.
* **Counting an update as a new key** (size drifts, the table grows early).
* **Forgetting to re-bucket on resize**: an entry's bucket depends on the
  capacity, so it cannot stay where it was.
* **Iterating in bucket order and calling it sorted.** `Keys` and `Items`
  sort explicitly.

## Related lessons

* `datastructures/array` (the growable array behind the buckets) and
  `datastructures/linkedlist` (chains are often linked lists).
* `datastructures/balancedtree`: an ordered map with O(log n) operations.
* `datastructures/trie`: a map specialised for string keys and prefixes.
