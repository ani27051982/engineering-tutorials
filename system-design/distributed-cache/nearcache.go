// Client-side near cache keeping hot keys in a small local LRU, revalidated
// against the owning node by version after a set interval.
//
// Author: Animesh Kumar Dubey

package dcache

import (
	"sync"
	"time"
)

// NearConfig configures the client-side near cache.
type NearConfig struct {
	// Capacity is how many hot keys the client keeps locally.
	Capacity int
	// HotAfter is how many reads of a key (through this client) make it
	// hot enough to keep locally. Keeping every key would just duplicate
	// the cluster in each client; hot keys are where a local copy pays.
	HotAfter int
	// RevalidateAfter is how long a local copy is served without asking
	// the cluster. After that the client sends its version and gets either
	// "not modified" (no value transferred) or the new value. It is the
	// bound on how stale a near-cache read can be.
	RevalidateAfter time.Duration
}

type nearEntry struct {
	value     string
	version   uint64
	checkedAt time.Time
}

// NearCache is a small LRU of hot keys inside one client process. It saves
// a network round trip per read of a hot key and, more importantly, keeps
// one viral key from melting the single node that owns it: each client
// absorbs its own reads of it.
//
// Invalidation is version based. An entry is served locally for
// RevalidateAfter; after that the next read revalidates it with the
// owning node (a conditional get carrying the cached version). The
// client's own writes and deletes drop its local entry at once. Writes by
// other clients are seen at the latest RevalidateAfter later: that is the
// staleness the near cache trades for its speed.
//
// NearCache is safe for concurrent use.
type NearCache struct {
	mu     sync.Mutex
	cfg    NearConfig
	clock  Clock
	data   *lru[nearEntry]
	counts map[string]int // reads seen per key, for hot-key admission
}

func newNearCache(cfg NearConfig, clock Clock) *NearCache {
	if cfg.HotAfter < 1 {
		cfg.HotAfter = 1
	}
	return &NearCache{cfg: cfg, clock: clock, data: newLRU[nearEntry](cfg.Capacity), counts: map[string]int{}}
}

// lookup returns the local entry and whether it is still fresh (may be
// served without asking the cluster).
func (n *NearCache) lookup(key string) (nearEntry, bool, bool) {
	n.mu.Lock()
	defer n.mu.Unlock()
	e, ok := n.data.get(key)
	if !ok {
		return nearEntry{}, false, false
	}
	fresh := n.clock.Now().Sub(e.checkedAt) < n.cfg.RevalidateAfter
	return e, fresh, true
}

// recordRead counts a read of key and reports whether the key is hot.
func (n *NearCache) recordRead(key string) bool {
	n.mu.Lock()
	defer n.mu.Unlock()
	// Bound the counter map: once it tracks many more keys than the cache
	// can hold, start counting afresh (a crude decay; a production near
	// cache would use a count-min sketch or a TinyLFU admission filter).
	if len(n.counts) > 16*n.data.capacity {
		n.counts = map[string]int{}
	}
	n.counts[key]++
	return n.counts[key] >= n.cfg.HotAfter
}

// put stores a value that was just read from the cluster.
func (n *NearCache) put(key, value string, version uint64) {
	n.mu.Lock()
	defer n.mu.Unlock()
	n.data.put(key, nearEntry{value: value, version: version, checkedAt: n.clock.Now()})
}

// revalidated marks the entry as confirmed current right now, but only if
// it still holds version: a concurrent write by this client may have
// dropped or replaced it meanwhile.
func (n *NearCache) revalidated(key string, version uint64) {
	n.mu.Lock()
	defer n.mu.Unlock()
	if e, ok := n.data.peek(key); ok && e.version == version {
		e.checkedAt = n.clock.Now()
		n.data.put(key, e)
	}
}

// remove drops key.
func (n *NearCache) remove(key string) {
	n.mu.Lock()
	defer n.mu.Unlock()
	n.data.remove(key)
}

// Len returns how many keys are held locally.
func (n *NearCache) Len() int {
	n.mu.Lock()
	defer n.mu.Unlock()
	return n.data.len()
}
