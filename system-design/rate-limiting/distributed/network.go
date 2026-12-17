// Network models between a gateway node and the store: how long a round
// trip takes and whether the store answers at all. The simulation uses a
// seeded model on a virtual clock; the HTTP server uses Healthy or Switch.
//
// Author: Animesh Kumar Dubey

package distributed

import (
	"math/rand"
	"sync"
	"sync/atomic"
	"time"
)

// Network decides the fate of one round trip that starts at now.
type Network interface {
	// Trip returns the round-trip latency and whether a reply comes back
	// at all (false: the store is down or partitioned away; the caller
	// waits until its timeout).
	Trip(now time.Time) (latency time.Duration, reachable bool)
}

// Healthy is an in-process store: no latency, always reachable.
type Healthy struct{}

// Trip implements Network.
func (Healthy) Trip(time.Time) (time.Duration, bool) { return 0, true }

// Switch is a store that can be taken down and brought back at run time
// (the HTTP server's fault injection and the integration tests use it).
type Switch struct{ down atomic.Bool }

// SetDown makes every round trip fail (true) or succeed again (false).
func (s *Switch) SetDown(v bool) { s.down.Store(v) }

// Down reports the current state.
func (s *Switch) Down() bool { return s.down.Load() }

// Trip implements Network.
func (s *Switch) Trip(time.Time) (time.Duration, bool) { return 0, !s.down.Load() }

// Outage is a time interval during which the store does not answer.
type Outage struct{ From, To time.Time }

// SimNetwork is a seeded latency model for the virtual-clock simulation:
// a fixed base (same-zone RTT), an exponential tail, rare slow spikes (a GC
// pause, a busy Redis running a slow command), and scheduled outages.
// It is deterministic for a given seed and call order.
type SimNetwork struct {
	mu        sync.Mutex
	rng       *rand.Rand
	Base      time.Duration // minimum round trip, e.g. 250 us
	TailMean  time.Duration // mean of the exponential extra, e.g. 150 us
	SpikeProb float64       // chance of a slow spike, e.g. 0.005
	SpikeMean time.Duration // mean extra delay of a spike, e.g. 8 ms
	Outages   []Outage
}

// NewSimNetwork returns the default same-zone model used by the load test.
func NewSimNetwork(seed int64) *SimNetwork {
	return &SimNetwork{
		rng: rand.New(rand.NewSource(seed)), Base: 250 * time.Microsecond, TailMean: 150 * time.Microsecond,
		SpikeProb: 0.005, SpikeMean: 8 * time.Millisecond,
	}
}

// Trip implements Network.
func (n *SimNetwork) Trip(now time.Time) (time.Duration, bool) {
	n.mu.Lock()
	defer n.mu.Unlock()
	for _, o := range n.Outages {
		if !now.Before(o.From) && now.Before(o.To) {
			return 0, false
		}
	}
	// Each float product is converted on its own line so no platform can
	// fuse it into a multiply-add: the numbers stay identical everywhere.
	tail := time.Duration(n.rng.ExpFloat64() * float64(n.TailMean))
	lat := n.Base + tail
	if n.rng.Float64() < n.SpikeProb {
		spike := time.Duration(n.rng.ExpFloat64() * float64(n.SpikeMean))
		lat += spike
	}
	return lat, true
}
