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
// one drops that to O(log log n). It needs no global scan: it asks "alive?"
// only about the backends it draws, and draws again when one is out (O(1) per
// pick while most backends are alive). And, because the choice is randomised,
// many independent load balancers with slightly stale counts do not all
// stampede the same "least loaded" backend, the classic failure of least
// connections at scale.
//
// The random source is injected so that tests and the regression golden
// files are deterministic.
type PowerOfTwoChoices struct {
	mu       sync.Mutex
	backends []*Backend
	rng      *rand.Rand
}

// maxMisses is how many backends that may not get traffic a sampling
// strategy draws before it gives up and scans the whole pool. The scan
// matters only when most of the pool is out; it finds the last survivors.
const maxMisses = 8

// NewPowerOfTwoChoices creates the strategy. A nil rng gets a random seed;
// pass a seeded one for repeatable picks.
func NewPowerOfTwoChoices(rng *rand.Rand, backends ...*Backend) *PowerOfTwoChoices {
	return &PowerOfTwoChoices{backends: backends, rng: randomOr(rng)}
}

// Name implements Strategy.
func (p *PowerOfTwoChoices) Name() string { return "power-of-two-choices" }

func (p *PowerOfTwoChoices) intN(n int) int {
	p.mu.Lock() // *rand.Rand is not safe for concurrent use
	defer p.mu.Unlock()
	return p.rng.IntN(n)
}

// Pick implements Strategy.
func (p *PowerOfTwoChoices) Pick(_ string, alive func(*Backend) bool) (*Backend, error) {
	if n := len(p.backends); n >= 2 {
		first := -1
		for misses := 0; misses < maxMisses; {
			var i int
			if first < 0 {
				i = p.intN(n)
			} else if i = p.intN(n - 1); i >= first {
				// The second index comes from the remaining n-1 slots,
				// shifted past the first. Drawing both independently would
				// sometimes compare a backend with itself, silently
				// degrading to plain random choice.
				i++
			}
			switch {
			case !isAlive(alive, p.backends[i]):
				misses++
			case first < 0:
				first = i
			default:
				return lessBusy(p.backends[first], p.backends[i]), nil
			}
		}
	}
	return p.scan(alive)
}

// scan is the slow path: list the alive backends, then sample two of them.
func (p *PowerOfTwoChoices) scan(alive func(*Backend) bool) (*Backend, error) {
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
	i, j := p.intN(len(candidates)), p.intN(len(candidates)-1)
	if j >= i {
		j++
	}
	return lessBusy(candidates[i], candidates[j]), nil
}

func lessBusy(a, b *Backend) *Backend {
	if b.Active() < a.Active() {
		return b
	}
	return a
}
