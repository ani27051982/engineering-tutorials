// Consistent hashing with bounded loads: keep key affinity, but never let
// one backend carry more than a fixed multiple of the average load, so a
// hot key or a skewed key space cannot melt a single backend.
//
// Author: Animesh Kumar Dubey

package lb

import "math"

// BoundedLoadHash is consistent hashing with bounded loads (Mirrokni,
// Thorup and Zadimoghaddam, 2016), the algorithm behind HAProxy's
// hash-balance-factor and Vimeo's and Google Cloud's affinity balancing.
//
// A key goes to its owner on the ring as usual, unless the owner already
// has more than Factor times the average in-flight load; then the search
// continues clockwise to the next backend under the bound. With Factor
// 1.25 no backend is given a request that would put it more than 25% above
// the average, rounded up to a whole request, whatever the key distribution,
// while most keys still land on their usual backend and keep their cache
// warm. With few requests in flight the rounding is large: the only request
// in a pool of 4 is already 4x the average.
//
// The trade-off is explicit: affinity becomes "usually" instead of
// "always". A request for a hot key may land on a second backend, which
// has to fetch the data again (a cache miss, or a stale read from a cache
// that is not invalidated; see README "Consistency choices").
type BoundedLoadHash struct {
	ring   *ConsistentHash
	factor float64
}

// NewBoundedLoadHash wraps a ring. factor below 1 becomes 1.25.
func NewBoundedLoadHash(ring *ConsistentHash, factor float64) *BoundedLoadHash {
	if factor < 1 {
		factor = 1.25
	}
	return &BoundedLoadHash{ring: ring, factor: factor}
}

// Name implements Strategy.
func (h *BoundedLoadHash) Name() string { return "bounded-load-hash" }

// Limit returns the most in-flight requests one backend may have before
// keys overflow to the next backend: ceil(factor * (total + 1) / n).
func (h *BoundedLoadHash) Limit(alive func(*Backend) bool) int64 {
	var total, n int64
	for _, b := range h.ring.Members() {
		if isAlive(alive, b) {
			total += b.Active()
			n++
		}
	}
	if n == 0 {
		return 0
	}
	return int64(math.Ceil(h.factor * float64(total+1) / float64(n)))
}

// Pick implements Strategy: the first backend clockwise from the key that
// is alive and under the load bound.
func (h *BoundedLoadHash) Pick(key string, alive func(*Backend) bool) (*Backend, error) {
	limit := h.Limit(alive)
	b, err := h.ring.Pick(key, func(b *Backend) bool { return isAlive(alive, b) && b.Active() < limit })
	if err == nil {
		return b, nil
	}
	// Some backend is always at or below the average, so this needs counts
	// that move while they are read (Pick and Acquire are separate steps,
	// so requests of the same moment can also pass the bound by a few).
	// Never fail a request because of the bound.
	return h.ring.Pick(key, alive)
}
