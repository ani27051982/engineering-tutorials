// Zone-aware routing: keep traffic in the caller's availability zone while
// that zone is healthy enough, and spill a proportional share to other
// zones when it is not.
//
// Author: Animesh Kumar Dubey

package lb

import (
	"math/rand/v2"
	"sync"
)

// ZoneAware prefers backends in the local zone.
//
// Cross-zone traffic costs money (cloud providers bill inter-zone bytes)
// and adds about 0.5 to 2 ms per hop, so a proxy in zone A should use the
// backends in zone A. But if half of zone A's backends are down, sending
// all of zone A's traffic to the remaining half overloads them. The fix is
// Envoy's overprovisioning factor (1.4 by default): the local zone keeps
// min(1, healthyFraction * factor) of the traffic and the rest spills over
// to the other zones.
//
//	healthy local backends   local share (factor 1.4)
//	100%                     100%
//	75%                      100%  (0.75 * 1.4 = 1.05, capped)
//	50%                      70%
//	0%                       0%   (everything spills over)
//
// Within the chosen zone it uses power of two choices.
type ZoneAware struct {
	local         string
	overprovision float64
	mu            sync.Mutex
	rng           *rand.Rand
	localPool     []*Backend
	localP2C      *PowerOfTwoChoices
	remoteP2C     *PowerOfTwoChoices
}

// NewZoneAware creates the strategy for a proxy running in zone local.
// overprovision below 1 becomes 1.4 (Envoy's default).
func NewZoneAware(local string, overprovision float64, rng *rand.Rand, backends ...*Backend) *ZoneAware {
	if overprovision < 1 {
		overprovision = 1.4
	}
	if rng == nil {
		rng = rand.New(rand.NewPCG(7, 8))
	}
	z := &ZoneAware{local: local, overprovision: overprovision, rng: rng}
	var remote []*Backend
	for _, b := range backends {
		if b.Zone == local {
			z.localPool = append(z.localPool, b)
		} else {
			remote = append(remote, b)
		}
	}
	z.localP2C = NewPowerOfTwoChoices(rand.New(rand.NewPCG(rng.Uint64(), rng.Uint64())), z.localPool...)
	z.remoteP2C = NewPowerOfTwoChoices(rand.New(rand.NewPCG(rng.Uint64(), rng.Uint64())), remote...)
	return z
}

// Name implements Strategy.
func (z *ZoneAware) Name() string { return "zone-aware" }

// LocalShare returns the share of requests that stays in the local zone
// given the alive predicate.
func (z *ZoneAware) LocalShare(alive func(*Backend) bool) float64 {
	if len(z.localPool) == 0 {
		return 0
	}
	healthy := 0
	for _, b := range z.localPool {
		if isAlive(alive, b) {
			healthy++
		}
	}
	share := float64(healthy) / float64(len(z.localPool)) * z.overprovision
	if share > 1 {
		share = 1
	}
	return share
}

// Pick implements Strategy. If the chosen side has no alive backend the
// other side is tried, so a request fails only when every zone is down.
func (z *ZoneAware) Pick(key string, alive func(*Backend) bool) (*Backend, error) {
	share := z.LocalShare(alive)
	z.mu.Lock()
	u := z.rng.Float64()
	z.mu.Unlock()
	first, second := z.localP2C, z.remoteP2C
	if u >= share {
		first, second = second, first
	}
	if b, err := first.Pick(key, alive); err == nil {
		return b, nil
	}
	return second.Pick(key, alive)
}

// ZoneCounts is a helper for tests and the golden files: picks n times and
// counts requests per zone.
func ZoneCounts(s Strategy, n int, alive func(*Backend) bool) map[string]int {
	out := map[string]int{}
	for i := 0; i < n; i++ {
		if b, err := s.Pick("", alive); err == nil {
			out[b.Zone]++
		} else {
			out["error"]++
		}
	}
	return out
}
