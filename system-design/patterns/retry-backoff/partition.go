// Partitioning for retries: requests are routed to shards by key with a
// consistent-hash ring, and each shard gets its own retry budget
// (BudgetSet). Rebalancing (adding a shard, or taking a dead one out of the
// ring) moves only the keys on the arcs that change hands.
//
// Author: Animesh Kumar Dubey

package retry

import (
	"hash/fnv"
	"sort"
	"strconv"
	"sync"
)

// Ring is a consistent-hash ring with virtual nodes.
type Ring struct {
	mu     sync.RWMutex
	vnodes int
	points []uint64
	owner  map[uint64]string
	shards map[string]bool
}

// NewRing creates a ring with vnodes points per shard (at least 1).
func NewRing(vnodes int, shards ...string) *Ring {
	if vnodes < 1 {
		vnodes = 1
	}
	r := &Ring{vnodes: vnodes, owner: map[uint64]string{}, shards: map[string]bool{}}
	for _, s := range shards {
		r.Add(s)
	}
	return r
}

func hash64(s string) uint64 {
	h := fnv.New64a()
	_, _ = h.Write([]byte(s))
	x := h.Sum64()
	// FNV alone clusters similar strings; a final mix spreads them.
	x ^= x >> 33
	x *= 0xff51afd7ed558ccd
	x ^= x >> 33
	return x
}

// Add puts a shard on the ring (no-op if present).
func (r *Ring) Add(shard string) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.shards[shard] {
		return
	}
	r.shards[shard] = true
	for i := 0; i < r.vnodes; i++ {
		p := hash64(shard + "#" + strconv.Itoa(i))
		r.owner[p] = shard
		r.points = append(r.points, p)
	}
	sort.Slice(r.points, func(i, j int) bool { return r.points[i] < r.points[j] })
}

// Remove takes a shard off the ring; its keys move to the next shards
// clockwise.
func (r *Ring) Remove(shard string) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if !r.shards[shard] {
		return
	}
	delete(r.shards, shard)
	kept := r.points[:0]
	for _, p := range r.points {
		if r.owner[p] == shard {
			delete(r.owner, p)
			continue
		}
		kept = append(kept, p)
	}
	r.points = kept
}

// Owner returns the shard that owns key ("" on an empty ring).
func (r *Ring) Owner(key string) string {
	r.mu.RLock()
	defer r.mu.RUnlock()
	if len(r.points) == 0 {
		return ""
	}
	h := hash64(key)
	i := sort.Search(len(r.points), func(i int) bool { return r.points[i] >= h })
	if i == len(r.points) {
		i = 0 // wrap around
	}
	return r.owner[r.points[i]]
}

// Shards lists the shards on the ring, sorted.
func (r *Ring) Shards() []string {
	r.mu.RLock()
	defer r.mu.RUnlock()
	out := make([]string, 0, len(r.shards))
	for s := range r.shards {
		out = append(out, s)
	}
	sort.Strings(out)
	return out
}
