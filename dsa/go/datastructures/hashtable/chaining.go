// Int-to-int hash table using separate chaining, doubling its bucket array to
// keep the load factor at most three quarters.
//
// Author: Animesh Kumar Dubey

package hashtable

// ChainingHashTable maps int keys to int values with separate chaining: an
// array of buckets, each a slice ("chain") of the entries whose key hashes
// there. A collision just makes a chain longer.
//
// Invariants:
//   - every entry sits in chain bucket(entry.Key, len(buckets));
//   - a key appears at most once in the whole table;
//   - size is the total number of entries and 4*size <= 3*len(buckets)
//     (load factor at most 3/4), so chains stay short on average.
//
// The zero value is not ready to use; call NewChaining.
type ChainingHashTable struct {
	buckets [][]Entry
	size    int
}

// NewChaining returns an empty table with InitialCapacity buckets.
func NewChaining() *ChainingHashTable {
	return &ChainingHashTable{buckets: make([][]Entry, InitialCapacity)}
}

// chain returns the index of key's bucket.
func (h *ChainingHashTable) chain(key int) int { return bucket(key, len(h.buckets)) }

// grow doubles the number of buckets and re-buckets every entry: an entry's
// bucket depends on the capacity, so entries cannot stay where they were.
// Old buckets are visited 0..cap-1, each chain front to back, and each entry
// is appended to its new chain.
//
// Complexity: O(n + capacity).
func (h *ChainingHashTable) grow() {
	old := h.buckets
	h.buckets = make([][]Entry, 2*len(old))
	for _, chain := range old {
		for _, e := range chain {
			b := h.chain(e.Key)
			h.buckets[b] = append(h.buckets[b], e)
		}
	}
}

// Put stores value under key. It returns true if key was new and false if an
// existing value was replaced. Replacing never resizes and never changes
// Size. A NEW key first doubles the table if storing it would push the load
// factor over 3/4, then goes to the END of its chain.
//
// Complexity: O(1) expected (chains are short), O(n) worst case when every
// key collides; a resize is O(n) but amortised O(1).
func (h *ChainingHashTable) Put(key, value int) bool {
	b := h.chain(key)
	for i := range h.buckets[b] {
		if h.buckets[b][i].Key == key {
			h.buckets[b][i].Value = value // update in place: no growth, no count
			return false
		}
	}
	if exceedsLoadFactor(h.size+1, len(h.buckets)) {
		h.grow()
		b = h.chain(key) // the capacity changed, so the bucket did too
	}
	h.buckets[b] = append(h.buckets[b], Entry{key, value})
	h.size++
	return true
}

// Get returns the value stored under key, or ErrKeyNotFound.
//
// Complexity: O(1) expected, O(n) worst case.
func (h *ChainingHashTable) Get(key int) (int, error) {
	for _, e := range h.buckets[h.chain(key)] {
		if e.Key == key {
			return e.Value, nil
		}
	}
	return 0, notFound(key)
}

// Contains reports whether key is stored.
//
// Complexity: O(1) expected, O(n) worst case.
func (h *ChainingHashTable) Contains(key int) bool {
	_, err := h.Get(key)
	return err == nil
}

// Remove deletes key and reports whether it was stored. The table never
// shrinks.
//
// Complexity: O(1) expected, O(n) worst case.
func (h *ChainingHashTable) Remove(key int) bool {
	b := h.chain(key)
	for i, e := range h.buckets[b] {
		if e.Key == key {
			h.buckets[b] = append(h.buckets[b][:i], h.buckets[b][i+1:]...)
			h.size--
			return true
		}
	}
	return false
}

// Size returns the number of stored keys.
//
// Complexity: O(1).
func (h *ChainingHashTable) Size() int { return h.size }

// IsEmpty reports whether no key is stored.
//
// Complexity: O(1).
func (h *ChainingHashTable) IsEmpty() bool { return h.size == 0 }

// Capacity returns the number of buckets.
//
// Complexity: O(1).
func (h *ChainingHashTable) Capacity() int { return len(h.buckets) }

// Items returns every entry sorted by key (never nil).
//
// Complexity: O(n log n + capacity), because of the sort.
func (h *ChainingHashTable) Items() []Entry {
	out := make([]Entry, 0, h.size)
	for _, chain := range h.buckets {
		out = append(out, chain...)
	}
	return sortEntries(out)
}

// Keys returns every key in ascending order (never nil).
//
// Complexity: O(n log n + capacity).
func (h *ChainingHashTable) Keys() []int { return keysOf(h.Items()) }
