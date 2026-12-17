// Weighted least-request strategy over a dynamic Pool: sample k backends
// and keep the one with the best weight / (active + 1), where weight
// includes the slow-start ramp. With k = 2 and equal weights this is power
// of two choices.
//
// Author: Animesh Kumar Dubey

package lb

import (
	"math/rand/v2"
	"sync"
)

// LeastRequest is Envoy's LEAST_REQUEST balancer, generalised:
//
//   - it reads its members from a Pool on every pick, so backends can be
//     added (in slow start) and removed (draining) while traffic flows;
//   - it samples Choices distinct candidates (2 by default) and picks the
//     highest score weight * slowStart / (active + 1).
//
// Dividing by active + 1 (not active) keeps idle backends comparable by
// weight. Multiplying by the slow-start factor means a backend that was
// added 3 s into a 30 s window wins only against much busier peers, so it
// warms up on a trickle of traffic instead of a flood.
type LeastRequest struct {
	pool    *Pool
	choices int
	mu      sync.Mutex
	rng     *rand.Rand
}

// NewLeastRequest creates the strategy. choices below 2 becomes 2; a nil
// rng gets a fixed seed.
func NewLeastRequest(pool *Pool, choices int, rng *rand.Rand) *LeastRequest {
	if choices < 2 {
		choices = 2
	}
	if rng == nil {
		rng = rand.New(rand.NewPCG(5, 6))
	}
	return &LeastRequest{pool: pool, choices: choices, rng: rng}
}

// Name implements Strategy.
func (l *LeastRequest) Name() string { return "least-request" }

// Pick implements Strategy. Draining backends are never chosen.
func (l *LeastRequest) Pick(_ string, alive func(*Backend) bool) (*Backend, error) {
	var cands []*Backend
	for _, b := range l.pool.Backends() {
		if l.pool.Admits(b) && isAlive(alive, b) {
			cands = append(cands, b)
		}
	}
	if len(cands) == 0 {
		return nil, ErrNoBackend
	}
	k := l.choices
	if k > len(cands) {
		k = len(cands)
	}
	l.mu.Lock()
	// Partial Fisher-Yates: the first k entries become a uniform sample of
	// k distinct candidates.
	for i := 0; i < k; i++ {
		j := i + l.rng.IntN(len(cands)-i)
		cands[i], cands[j] = cands[j], cands[i]
	}
	l.mu.Unlock()
	best, bestScore := cands[0], -1.0
	for _, b := range cands[:k] {
		score := l.pool.EffectiveWeight(b) / float64(b.Active()+1)
		if score > bestScore {
			best, bestScore = b, score
		}
	}
	return best, nil
}
