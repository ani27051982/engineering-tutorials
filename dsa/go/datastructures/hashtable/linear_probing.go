// Int-to-int open-addressing hash table with linear probing, tombstones for
// removals and rebuilding to keep a quarter of slots empty.
//
// Author: Animesh Kumar Dubey

package hashtable

// slotState says what a slot of a LinearProbingHashTable holds.
type slotState uint8

const (
	empty     slotState = iota // never used since the last rebuild: ends every probe
	occupied                   // holds a live entry
	tombstone                  // held an entry that was removed: probes walk past it
)

// slot is one cell of the open-addressing array.
type slot struct {
	state slotState
	entry Entry
}

// LinearProbingHashTable maps int keys to int values with open addressing:
// all entries live in one array of slots. A key that collides goes to the
// next free slot (bucket, bucket+1, bucket+2, ... wrapping round).
//
// Removal cannot simply empty a slot: a later key of the same cluster may
// have been placed past it, and a lookup stops at the first EMPTY slot.
// So Remove leaves a TOMBSTONE, which lookups walk past and inserts may
// reuse.
//
// Invariants:
//   - every live key k sits at the first slot of its probe sequence
//     bucket(k), +1, +2, ... that is not occupied by another key, and no
//     EMPTY slot lies between bucket(k) and k's slot;
//   - 4*(size + tombstones) <= 3*capacity, so at least a quarter of the
//     slots are EMPTY and every probe terminates.
//
// The zero value is not ready to use; call NewLinearProbing.
type LinearProbingHashTable struct {
	slots      []slot
	size       int
	tombstones int
}

// NewLinearProbing returns an empty table with InitialCapacity slots.
func NewLinearProbing() *LinearProbingHashTable {
	return &LinearProbingHashTable{slots: make([]slot, InitialCapacity)}
}

// find returns the slot index holding key, or -1. It stops at the first
// EMPTY slot and walks past tombstones.
func (h *LinearProbingHashTable) find(key int) int {
	capacity := len(h.slots)
	for i, steps := bucket(key, capacity), 0; steps < capacity; i, steps = (i+1)%capacity, steps+1 {
		switch s := h.slots[i]; s.state {
		case empty:
			return -1
		case occupied:
			if s.entry.Key == key {
				return i
			}
		}
	}
	return -1
}

// storeInFirstEmpty puts e in the first EMPTY slot of its probe sequence.
// Only used right after a rebuild, when there are no tombstones.
func (h *LinearProbingHashTable) storeInFirstEmpty(e Entry) {
	capacity := len(h.slots)
	i := bucket(e.Key, capacity)
	for h.slots[i].state != empty {
		i = (i + 1) % capacity
	}
	h.slots[i] = slot{state: occupied, entry: e}
}

// rebuild re-inserts the live entries (old slots in order 0..cap-1) into an
// all-EMPTY array of the given capacity, dropping every tombstone.
//
// Complexity: O(capacity).
func (h *LinearProbingHashTable) rebuild(capacity int) {
	old := h.slots
	h.slots = make([]slot, capacity)
	h.tombstones = 0
	for _, s := range old {
		if s.state == occupied {
			h.storeInFirstEmpty(s.entry)
		}
	}
}

// Put stores value under key and returns true if key was new, false if an
// existing value was replaced. Exactly:
//
//  1. Probe from bucket(key) to the first EMPTY slot or the key, remembering
//     the first tombstone. Found the key: update it and return false.
//  2. The key is new. If 4*(size + tombstones + 1) > 3*capacity, rebuild:
//     at double capacity if the LIVE keys alone need it
//     (4*(size+1) > 3*capacity), otherwise at the same capacity, which just
//     clears the tombstones. Then store the key in its first EMPTY slot.
//  3. Otherwise reuse the first tombstone seen, or else the EMPTY slot that
//     ended the probe.
//
// Counting tombstones toward the load factor is what guarantees EMPTY slots
// remain; without it, insert/remove churn could fill every slot with
// tombstones and a lookup for a missing key would loop forever.
//
// Complexity: O(1) expected, O(n) worst case; rebuilds amortised O(1).
func (h *LinearProbingHashTable) Put(key, value int) bool {
	capacity := len(h.slots)
	firstTombstone, stop := -1, -1
	for i, steps := bucket(key, capacity), 0; steps < capacity; i, steps = (i+1)%capacity, steps+1 {
		s := &h.slots[i]
		if s.state == empty {
			stop = i
			break
		}
		if s.state == tombstone {
			if firstTombstone < 0 {
				firstTombstone = i
			}
			continue
		}
		if s.entry.Key == key {
			s.entry.Value = value
			return false
		}
	}
	e := Entry{key, value}
	switch {
	case exceedsLoadFactor(h.size+h.tombstones+1, capacity):
		newCapacity := capacity
		if exceedsLoadFactor(h.size+1, capacity) {
			newCapacity = 2 * capacity
		}
		h.rebuild(newCapacity)
		h.storeInFirstEmpty(e)
	case firstTombstone >= 0:
		h.slots[firstTombstone] = slot{state: occupied, entry: e}
		h.tombstones--
	default:
		h.slots[stop] = slot{state: occupied, entry: e}
	}
	h.size++
	return true
}

// Get returns the value stored under key, or ErrKeyNotFound.
//
// Complexity: O(1) expected, O(n) worst case.
func (h *LinearProbingHashTable) Get(key int) (int, error) {
	if i := h.find(key); i >= 0 {
		return h.slots[i].entry.Value, nil
	}
	return 0, notFound(key)
}

// Contains reports whether key is stored.
//
// Complexity: O(1) expected, O(n) worst case.
func (h *LinearProbingHashTable) Contains(key int) bool { return h.find(key) >= 0 }

// Remove deletes key and reports whether it was stored. The slot becomes a
// TOMBSTONE, never EMPTY: an EMPTY slot would cut the probe sequence of every
// key stored after it in the same cluster.
//
// Complexity: O(1) expected, O(n) worst case.
func (h *LinearProbingHashTable) Remove(key int) bool {
	i := h.find(key)
	if i < 0 {
		return false
	}
	h.slots[i] = slot{state: tombstone}
	h.size--
	h.tombstones++
	return true
}

// Size returns the number of stored keys.
//
// Complexity: O(1).
func (h *LinearProbingHashTable) Size() int { return h.size }

// IsEmpty reports whether no key is stored.
//
// Complexity: O(1).
func (h *LinearProbingHashTable) IsEmpty() bool { return h.size == 0 }

// Capacity returns the number of slots.
//
// Complexity: O(1).
func (h *LinearProbingHashTable) Capacity() int { return len(h.slots) }

// Items returns every entry sorted by key (never nil).
//
// Complexity: O(n log n + capacity).
func (h *LinearProbingHashTable) Items() []Entry {
	out := make([]Entry, 0, h.size)
	for _, s := range h.slots {
		if s.state == occupied {
			out = append(out, s.entry)
		}
	}
	return sortEntries(out)
}

// Keys returns every key in ascending order (never nil).
//
// Complexity: O(n log n + capacity).
func (h *LinearProbingHashTable) Keys() []int { return keysOf(h.Items()) }
