// Smooth weighted round-robin load-balancing strategy, as in nginx, that
// interleaves backends in proportion to their weights without bursts.
//
// Author: Animesh Kumar Dubey

package lb

import "sync"

// SmoothWeightedRoundRobin is nginx's smooth weighted round robin.
//
// Naive weighted round robin with weights {A:5, B:1, C:1} sends five
// requests in a row to A, then one to B and one to C: bursts. The smooth
// variant interleaves them as A A B A C A A, so a heavy backend never gets
// a long run of consecutive requests.
//
// Algorithm, on every pick, over the alive backends only:
//  1. current[i] += weight[i] for every backend
//  2. choose the backend with the largest current (ties: first in the list)
//  3. current[chosen] -= total weight
//
// Over any window of sum(weights) picks each backend is chosen exactly
// weight times. When to pick it: backends of different sizes (a 16-core box
// next to 4-core boxes) with requests of roughly equal cost.
type SmoothWeightedRoundRobin struct {
	mu       sync.Mutex
	backends []*Backend
	current  []int // parallel to backends
}

// NewSmoothWeightedRoundRobin creates the strategy. Weights come from each
// Backend's Weight field.
func NewSmoothWeightedRoundRobin(backends ...*Backend) *SmoothWeightedRoundRobin {
	return &SmoothWeightedRoundRobin{backends: backends, current: make([]int, len(backends))}
}

// Name implements Strategy.
func (s *SmoothWeightedRoundRobin) Name() string { return "smooth-weighted-round-robin" }

// Pick implements Strategy.
func (s *SmoothWeightedRoundRobin) Pick(_ string, alive func(*Backend) bool) (*Backend, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	total, best := 0, -1
	for i, b := range s.backends {
		if !isAlive(alive, b) {
			// A dead backend neither gains nor keeps credit. Without this
			// reset it would come back with a large stored "current" and
			// receive a burst of requests the moment it recovers.
			s.current[i] = 0
			continue
		}
		s.current[i] += b.Weight
		total += b.Weight
		if best == -1 || s.current[i] > s.current[best] {
			best = i
		}
	}
	if best == -1 {
		return nil, ErrNoBackend
	}
	s.current[best] -= total
	return s.backends[best], nil
}
