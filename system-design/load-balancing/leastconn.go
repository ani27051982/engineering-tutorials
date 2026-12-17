// Least-connections load-balancing strategy that picks the alive backend with
// the fewest in-flight requests, breaking ties from a rotating start.
//
// Author: Animesh Kumar Dubey

package lb

import "sync"

// LeastConnections sends each request to the alive backend with the fewest
// in-flight requests (Backend.Active).
//
// When to pick it: request cost varies a lot (a report export next to a
// health check), or backends slow down unpredictably. A backend that is
// stuck on slow work accumulates active requests and automatically gets
// fewer new ones, which round robin cannot do.
//
// Cost: it needs an accurate, shared view of active counts. Behind several
// load balancers each one only sees its own connections, so the signal is
// partial. Power of two choices is the usual answer at that scale.
type LeastConnections struct {
	mu       sync.Mutex
	backends []*Backend
	start    int // rotating tie-break offset
}

// NewLeastConnections creates the strategy.
func NewLeastConnections(backends ...*Backend) *LeastConnections {
	return &LeastConnections{backends: backends}
}

// Name implements Strategy.
func (l *LeastConnections) Name() string { return "least-connections" }

// Pick implements Strategy.
//
// Ties are broken by scanning from a rotating start index. Always scanning
// from index 0 would send every request to the first backend whenever the
// pool is idle (all counts 0), which is exactly the moment a burst arrives.
func (l *LeastConnections) Pick(_ string, alive func(*Backend) bool) (*Backend, error) {
	l.mu.Lock()
	defer l.mu.Unlock()
	n := len(l.backends)
	var best *Backend
	for i := 0; i < n; i++ {
		b := l.backends[(l.start+i)%n]
		if !isAlive(alive, b) {
			continue
		}
		if best == nil || b.Active() < best.Active() {
			best = b
		}
	}
	if best == nil {
		return nil, ErrNoBackend
	}
	if n > 0 {
		l.start = (l.start + 1) % n
	}
	return best, nil
}
