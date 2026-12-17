// Power-of-two-choices load-balancing strategy that samples two random alive
// backends and picks the one with fewer in-flight requests.
//
// Author: Animesh Kumar Dubey

package lb

import (
	"math/rand/v2"
	"sync"
)

// PowerOfTwoChoices picks two distinct alive backends at random and sends
// the request to the one with fewer in-flight requests.
//
// Why it works: purely random choice leaves the busiest backend with
// O(log n / log log n) excess load; sampling just two and taking the better
// one drops that to O(log log n). It needs no global scan (O(1) per pick)
// and, because the choice is randomised, many independent load balancers
// with slightly stale counts do not all stampede the same "least loaded"
// backend, the classic failure of least connections at scale.
//
// The random source is injected so that tests and the regression golden
// files are deterministic.
type PowerOfTwoChoices struct {
	mu       sync.Mutex
	backends []*Backend
	rng      *rand.Rand
}

// NewPowerOfTwoChoices creates the strategy. A nil rng gets a fixed seed,
// which is fine for teaching; production code would seed from the OS.
func NewPowerOfTwoChoices(rng *rand.Rand, backends ...*Backend) *PowerOfTwoChoices {
	if rng == nil {
		rng = rand.New(rand.NewPCG(1, 2))
	}
	return &PowerOfTwoChoices{backends: backends, rng: rng}
}

// Name implements Strategy.
func (p *PowerOfTwoChoices) Name() string { return "power-of-two-choices" }

// Pick implements Strategy.
func (p *PowerOfTwoChoices) Pick(_ string, alive func(*Backend) bool) (*Backend, error) {
	candidates := make([]*Backend, 0, len(p.backends))
	for _, b := range p.backends {
		if isAlive(alive, b) {
			candidates = append(candidates, b)
		}
	}
	switch len(candidates) {
	case 0:
		return nil, ErrNoBackend
	case 1:
		return candidates[0], nil
	}
	p.mu.Lock() // *rand.Rand is not safe for concurrent use
	i := p.rng.IntN(len(candidates))
	// Draw the second index from the remaining n-1 slots and shift it past
	// i. Drawing both independently would sometimes compare a backend with
	// itself, silently degrading to plain random choice.
	j := p.rng.IntN(len(candidates) - 1)
	p.mu.Unlock()
	if j >= i {
		j++
	}
	a, b := candidates[i], candidates[j]
	if b.Active() < a.Active() {
		return b, nil
	}
	return a, nil
}
