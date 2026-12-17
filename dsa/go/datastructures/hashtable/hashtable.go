// Package hashtable implements two classic hash tables from integer keys to
// integer values:
//
//   - ChainingHashTable: separate chaining, every bucket is a list of
//     entries (chaining.go);
//   - LinearProbingHashTable: open addressing with linear probing and
//     tombstones, every slot holds at most one entry (linear_probing.go).
//
// Both use the same identity hash with a FLOORED modulo, the same initial
// capacity (8) and the same maximum load factor (3/4), so their capacities
// always agree. The identity hash is deliberately simple: it makes collisions
// easy to construct (1, 9, 17 and -7 all land in bucket 1 of 8) so the
// lessons and tests can exercise them. A production table (Go's built-in
// map) uses a randomly seeded hash to defeat crafted collisions.
//
// Author: Animesh Kumar Dubey
package hashtable

import (
	"cmp"
	"errors"
	"fmt"
	"slices"
)

// InitialCapacity is the number of buckets (chaining) or slots (probing) of
// a new table.
const InitialCapacity = 8

// ErrKeyNotFound is returned by Get for a key that is not stored. It is
// wrapped with the key, so compare with errors.Is.
var ErrKeyNotFound = errors.New("key not found")

// Entry is one key/value pair, as returned by Items.
type Entry struct {
	Key   int
	Value int
}

// bucket maps key to [0, capacity) with a FLOORED modulo. Go's % keeps the
// sign of the dividend (-1 % 8 == -1), which would index out of range, so we
// add capacity and take the remainder again: bucket(-1, 8) == 7.
func bucket(key, capacity int) int {
	return ((key % capacity) + capacity) % capacity
}

// exceedsLoadFactor reports whether holding `used` occupied places in a table
// of `capacity` places would exceed the maximum load factor 3/4. Comparing
// 4*used > 3*capacity in integers avoids floating-point rounding.
func exceedsLoadFactor(used, capacity int) bool {
	return 4*used > 3*capacity
}

// notFound wraps ErrKeyNotFound with the key.
func notFound(key int) error { return fmt.Errorf("%w: %d", ErrKeyNotFound, key) }

// sortEntries sorts entries by key; keys are unique, so this is a total
// order. The tables store entries in bucket order, which tells the reader
// nothing, so every listing is sorted.
func sortEntries(entries []Entry) []Entry {
	slices.SortFunc(entries, func(a, b Entry) int { return cmp.Compare(a.Key, b.Key) })
	return entries
}

// keysOf returns the keys of sorted entries (never nil).
func keysOf(entries []Entry) []int {
	keys := make([]int, len(entries))
	for i, e := range entries {
		keys[i] = e.Key
	}
	return keys
}
