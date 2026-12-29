// Hot keys: finding them with a Space-Saving top-k counter, and spreading
// one key over several nodes by salting it.
//
// Author: Animesh Kumar Dubey

package chash

import (
	"sort"
	"strconv"
	"sync"
)

// KeyCount is one entry of a TopK: Count may overestimate the true count by
// at most Error.
type KeyCount struct {
	Key   string `json:"key"`
	Count uint64 `json:"count"`
	Error uint64 `json:"error"`
}

// TopK finds the most frequent keys of a stream in fixed memory with the
// Space-Saving algorithm (Metwally, Agrawal and El Abbadi, 2005): k
// counters; a key that is not counted replaces the smallest counter and
// inherits its count (as its possible error). Any key whose true frequency
// is above total/k is guaranteed to be in the table, which is exactly the
// guarantee needed to find hot keys.
//
// This is how a router or a cache node can notice its own hot keys without
// a map of every key it has ever seen. The counts never fade: they cover
// the stream since NewTopK, so a key that turns hot today can stay behind
// yesterday's for a long time. A long-running service starts a new table
// (or halves every counter) every few minutes. TopK is safe for concurrent
// use.
type TopK struct {
	mu      sync.Mutex
	k       int
	entries []KeyCount
	index   map[string]int
	total   uint64
}

// NewTopK keeps k counters (values below 1 become 1).
func NewTopK(k int) *TopK {
	return &TopK{k: max(k, 1), index: map[string]int{}}
}

// Observe counts one occurrence of key.
func (t *TopK) Observe(key string) {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.total++
	if i, ok := t.index[key]; ok {
		t.entries[i].Count++
		return
	}
	if len(t.entries) < t.k {
		t.index[key] = len(t.entries)
		t.entries = append(t.entries, KeyCount{Key: key, Count: 1})
		return
	}
	// Replace the smallest counter (ties: the smallest key, so the table
	// does not depend on map order).
	m := 0
	for i, e := range t.entries {
		if e.Count < t.entries[m].Count || (e.Count == t.entries[m].Count && e.Key < t.entries[m].Key) {
			m = i
		}
	}
	old := t.entries[m]
	delete(t.index, old.Key)
	t.entries[m] = KeyCount{Key: key, Count: old.Count + 1, Error: old.Count}
	t.index[key] = m
}

// Total returns the number of observations.
func (t *TopK) Total() uint64 {
	t.mu.Lock()
	defer t.mu.Unlock()
	return t.total
}

// Top returns the n largest counters, largest first (ties by key).
func (t *TopK) Top(n int) []KeyCount {
	t.mu.Lock()
	out := append([]KeyCount(nil), t.entries...)
	t.mu.Unlock()
	sort.Slice(out, func(i, j int) bool {
		if out[i].Count != out[j].Count {
			return out[i].Count > out[j].Count
		}
		return out[i].Key < out[j].Key
	})
	if n >= 0 && n < len(out) {
		out = out[:n]
	}
	return out
}

// IsHot reports whether key is guaranteed (count minus error) to make up
// at least minShare of the stream, once at least minTotal observations have
// been seen. Using the guaranteed count means a key that only inherited a
// large counter is never declared hot by mistake.
func (t *TopK) IsHot(key string, minShare float64, minTotal uint64) bool {
	t.mu.Lock()
	defer t.mu.Unlock()
	if t.total < minTotal {
		return false
	}
	i, ok := t.index[key]
	if !ok {
		return false
	}
	e := t.entries[i]
	return float64(e.Count-e.Error) >= minShare*float64(t.total)
}

// SaltedKey is copy number salt of a hot key: "<key>~<salt>". Each salted
// copy hashes to its own place on the ring, so the copies of one hot key
// land on different nodes.
func SaltedKey(key string, salt int) string { return key + "~" + strconv.Itoa(salt) }

// SaltedKeys returns all salts copies of key. A read picks one of them at
// random (spreading the read load salts ways); a write must update all of
// them (salts times the write work), or, for a counter, each writer adds to
// one copy and a read sums them all. Salting suits read-hot keys or
// additive values; it makes a write-hot key with ordinary values worse.
func SaltedKeys(key string, salts int) []string {
	out := make([]string, salts)
	for i := range out {
		out[i] = SaltedKey(key, i)
	}
	return out
}
