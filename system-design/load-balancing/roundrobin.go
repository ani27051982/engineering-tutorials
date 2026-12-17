// Round-robin load-balancing strategy that rotates requests through the
// backends, skipping ones that are currently ejected.
//
// Author: Animesh Kumar Dubey

package lb

import "sync"

// RoundRobin hands requests to backends in a fixed rotation: A, B, C, A, B, C.
//
// When to pick it: backends are identical, requests cost about the same and
// you want the simplest thing that spreads load evenly. It ignores how busy
// a backend currently is, so one slow request does not slow the rotation,
// which is great for uniform work and poor for very uneven requests.
type RoundRobin struct {
	mu       sync.Mutex
	backends []*Backend
	next     int // index of the backend to try first on the next Pick
}

// NewRoundRobin creates a round-robin strategy over the given backends.
func NewRoundRobin(backends ...*Backend) *RoundRobin {
	return &RoundRobin{backends: backends}
}

// Name implements Strategy.
func (r *RoundRobin) Name() string { return "round-robin" }

// Pick implements Strategy. Dead backends are skipped, and the rotation
// continues after the backend that was actually chosen, so the survivors
// still share the load evenly while one backend is ejected.
func (r *RoundRobin) Pick(_ string, alive func(*Backend) bool) (*Backend, error) {
	r.mu.Lock()
	defer r.mu.Unlock()
	n := len(r.backends)
	for i := 0; i < n; i++ {
		idx := (r.next + i) % n
		if b := r.backends[idx]; isAlive(alive, b) {
			r.next = (idx + 1) % n
			return b, nil
		}
	}
	return nil, ErrNoBackend
}
