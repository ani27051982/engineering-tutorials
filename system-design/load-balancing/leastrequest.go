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
// rng gets a random seed.
func NewLeastRequest(pool *Pool, choices int, rng *rand.Rand) *LeastRequest {
	if choices < 2 {
		choices = 2
	}
	return &LeastRequest{pool: pool, choices: choices, rng: randomOr(rng)}
}

// Name implements Strategy.
func (l *LeastRequest) Name() string { return "least-request" }

// Pick implements Strategy. Draining backends are never chosen.
//
// It draws members at random until it has k that may get traffic, so it
// looks at k backends and not at the whole pool while most are alive.
func (l *LeastRequest) Pick(_ string, alive func(*Backend) bool) (*Backend, error) {
	n := l.pool.size()
	draw := sampler{n: n}
	var best *Backend
	bestScore, found := -1.0, 0
	consider := func(i int) {
		b, weight, ok := l.pool.memberAt(i)
		if !ok || !isAlive(alive, b) {
			return
		}
		found++
		if score := weight / float64(b.Active()+1); score > bestScore {
			best, bestScore = b, score
		}
	}
	for draw.drawn < n && found < l.choices && draw.drawn-found < maxMisses {
		l.mu.Lock() // *rand.Rand is not safe for concurrent use
		i := draw.next(l.rng)
		l.mu.Unlock()
		consider(i)
	}
	if best != nil && (found >= l.choices || draw.drawn >= n) {
		return best, nil
	}
	return l.scan(alive)
}

// scan is the slow path when most of the pool is out: list the members that
// may get traffic, then sample k of them.
func (l *LeastRequest) scan(alive func(*Backend) bool) (*Backend, error) {
	type candidate struct {
		b      *Backend
		weight float64
	}
	var cands []candidate
	for i, n := 0, l.pool.size(); i < n; i++ {
		if b, weight, ok := l.pool.memberAt(i); ok && isAlive(alive, b) {
			cands = append(cands, candidate{b, weight})
		}
	}
	var best *Backend
	bestScore := -1.0
	draw := sampler{n: len(cands)}
	for draw.drawn < min(l.choices, len(cands)) {
		l.mu.Lock()
		c := cands[draw.next(l.rng)]
		l.mu.Unlock()
		if score := c.weight / float64(c.b.Active()+1); score > bestScore {
			best, bestScore = c.b, score
		}
	}
	if best == nil {
		return nil, ErrNoBackend
	}
	return best, nil
}

// sampler draws distinct indexes from 0..n-1, uniformly. It is a
// Fisher-Yates shuffle that remembers only the entries it has moved, so
// drawing k of n costs nothing that grows with n.
type sampler struct {
	n, drawn int
	moved    [][2]int // position, value now stored there
}

func (s *sampler) at(pos int) int {
	for i := len(s.moved) - 1; i >= 0; i-- {
		if s.moved[i][0] == pos {
			return s.moved[i][1]
		}
	}
	return pos
}

func (s *sampler) next(rng *rand.Rand) int {
	j := s.drawn + rng.IntN(s.n-s.drawn)
	picked := s.at(j)
	s.moved = append(s.moved, [2]int{j, s.at(s.drawn)})
	s.drawn++
	return picked
}
