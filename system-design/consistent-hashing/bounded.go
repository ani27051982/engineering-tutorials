// Bounded-load consistent hashing: caps each node at a capacity factor above
// the average load and walks clockwise past full nodes.
//
// Author: Animesh Kumar Dubey

package chash

import (
	"errors"
	"math"
	"sync"
)

// ErrBadFactor is returned when a bounded-load capacity factor is not
// greater than 1. With a factor of exactly 1 every node may hold only the
// average, and rounding makes some requests unplaceable.
var ErrBadFactor = errors.New("chash: capacity factor must be greater than 1")

// ErrUnknownNode is returned when releasing load on a node that has none.
var ErrUnknownNode = errors.New("chash: node has no load to release")

// BoundedLoad is consistent hashing with bounded loads (Mirrokni, Thorup
// and Zadimoghaddam, 2016; used by Vimeo for video caches and by HAProxy's
// hash-balance-factor).
//
// Plain consistent hashing gives no guarantee for one node: an unlucky arc,
// or one hot key, can send it many times its share. Bounded load assigns no
// request to a node that already holds
//
//	capacity = ceil(factor * (load + 1) / nodes)
//
// where load is the total in-flight work. A request starts at its key's
// owner as usual, but if that node is full it walks clockwise to the next
// distinct node with room. Keys still prefer the same node (so caches stay
// warm). Because capacity * nodes >= factor * (load + 1) > load, some node
// always has room.
//
// The cap is checked when work is assigned, never afterwards. While work
// only arrives, no node goes above ceil(factor * average). When work
// finishes elsewhere the average falls, and a node that still holds its old
// work can then sit far above it until that work is done; it gets nothing
// new meanwhile. With less work than nodes the rounding up dominates: one
// request on four nodes is already four times the average.
//
// A lower factor balances better but sends more requests away from their
// preferred node (and so away from its warm cache). Every node has the same
// cap: weights on the ring are ignored, so on a weighted ring a big node is
// held to the same load as a small one.
//
// BoundedLoad is safe for concurrent use.
type BoundedLoad struct {
	mu       sync.Mutex
	ring     *Ring
	permille int // factor in thousandths, so all capacity maths is integer
	load     map[string]int
	total    int
}

// NewBoundedLoad wraps ring with a capacity factor (for example 1.25).
func NewBoundedLoad(ring *Ring, factor float64) (*BoundedLoad, error) {
	p := int(math.Round(factor * 1000))
	if p <= 1000 || math.IsNaN(factor) {
		return nil, ErrBadFactor
	}
	return &BoundedLoad{ring: ring, permille: p, load: map[string]int{}}, nil
}

// InFlight returns the total work not yet released, including work on nodes
// that have left the ring since.
func (b *BoundedLoad) InFlight() int {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.total
}

// Capacity returns the current per-node cap for the next request.
func (b *BoundedLoad) Capacity() int {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.capacity(b.ring.Len())
}

func (b *BoundedLoad) capacity(nodes int) int {
	if nodes == 0 {
		return 0
	}
	// ceil(p*(total+1) / (1000*nodes)) in integers.
	num := b.permille * (b.total + 1)
	den := 1000 * nodes
	return (num + den - 1) / den
}

// Acquire assigns one unit of work for key and returns the chosen node.
// The caller must call Release(node) when the work is done.
// The second result reports whether the key's preferred node was full and
// the request was pushed further round the ring.
func (b *BoundedLoad) Acquire(key string) (node string, displaced bool, err error) {
	b.mu.Lock()
	defer b.mu.Unlock()
	b.ring.mu.RLock()
	defer b.ring.mu.RUnlock()
	n := len(b.ring.nodes)
	if n == 0 {
		return "", false, ErrEmptyRing
	}
	limit := b.capacity(n)
	// The preference list is the same distinct-node walk used for
	// replicas, so overflow goes to the node that would hold the key's
	// second copy, which is the next best place for its data anyway.
	for i, cand := range b.ring.walk(Hash32(key), n) {
		if b.load[cand] < limit {
			b.load[cand]++
			b.total++
			return cand, i > 0, nil
		}
	}
	// Unreachable while factor > 1 (see the type comment); kept so a
	// future change that breaks the invariant fails loudly, not silently.
	return "", false, errors.New("chash: no node below capacity")
}

// Release finishes one unit of work on node.
func (b *BoundedLoad) Release(node string) error {
	b.mu.Lock()
	defer b.mu.Unlock()
	if b.load[node] == 0 {
		return ErrUnknownNode
	}
	b.load[node]--
	b.total--
	return nil
}

// Loads returns a copy of the in-flight work per node (nodes with no work
// are included with 0).
func (b *BoundedLoad) Loads() map[string]int {
	b.mu.Lock()
	defer b.mu.Unlock()
	out := map[string]int{}
	for _, n := range b.ring.Nodes() {
		out[n] = b.load[n]
	}
	return out
}
