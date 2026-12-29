// Partitioning: the shared cache is split over shards by a consistent-hash
// ring with virtual nodes, so adding a shard moves about 1/N of the keys
// instead of almost all of them. (The lease service is keyed the same way
// and could be split like this; here it is one map.) Moved keys arrive at their new shard empty: a rebalance is a
// partial cache flush, and the stampede protection has to absorb it.
//
// Author: Animesh Kumar Dubey

package stampede

import (
	"fmt"
	"hash/fnv"
	"sort"
)

// Ring maps keys to shard names. It is not safe for concurrent mutation;
// Store guards it with its own lock.
type Ring struct {
	vnodes int
	points []ringPoint // sorted by hash
	nodes  []string    // in the order they were added
}

type ringPoint struct {
	hash uint64
	node string
}

// NewRing builds a ring with vnodes points per node.
func NewRing(vnodes int, nodes ...string) *Ring {
	if vnodes < 1 {
		vnodes = 1
	}
	r := &Ring{vnodes: vnodes}
	for _, n := range nodes {
		r.Add(n)
	}
	return r
}

// HashKey is 64-bit FNV-1a, stable across runs and machines.
func HashKey(s string) uint64 {
	h := fnv.New64a()
	_, _ = h.Write([]byte(s))
	// FNV alone clusters similar strings ("item-1", "item-2"); a final
	// mix (from SplitMix64) spreads them over the whole ring.
	x := h.Sum64()
	x ^= x >> 30
	x *= 0xbf58476d1ce4e5b9
	x ^= x >> 27
	x *= 0x94d049bb133111eb
	x ^= x >> 31
	return x
}

// Add puts a node on the ring (a no-op if it is already there).
func (r *Ring) Add(node string) {
	for _, n := range r.nodes {
		if n == node {
			return
		}
	}
	r.nodes = append(r.nodes, node)
	for i := 0; i < r.vnodes; i++ {
		r.points = append(r.points, ringPoint{HashKey(fmt.Sprintf("%s#%d", node, i)), node})
	}
	sort.Slice(r.points, func(i, j int) bool {
		if r.points[i].hash != r.points[j].hash {
			return r.points[i].hash < r.points[j].hash
		}
		return r.points[i].node < r.points[j].node
	})
}

// Remove takes a node off the ring.
func (r *Ring) Remove(node string) {
	kept := r.points[:0]
	for _, p := range r.points {
		if p.node != node {
			kept = append(kept, p)
		}
	}
	r.points = kept
	nodes := r.nodes[:0]
	for _, n := range r.nodes {
		if n != node {
			nodes = append(nodes, n)
		}
	}
	r.nodes = nodes
}

// Nodes returns the node names in the order they were added.
func (r *Ring) Nodes() []string { return append([]string(nil), r.nodes...) }

// Owner returns the node that owns key: the first point clockwise from the
// key's hash.
func (r *Ring) Owner(key string) string {
	if len(r.points) == 0 {
		return ""
	}
	h := HashKey(key)
	i := sort.Search(len(r.points), func(i int) bool { return r.points[i].hash >= h })
	if i == len(r.points) {
		i = 0
	}
	return r.points[i].node
}
