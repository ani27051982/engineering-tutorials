// Health versus readiness. A shedding server is alive (restarting it would
// throw away a warm process and push its traffic onto the others) but it
// should not look like a good place to send more traffic. So the service
// answers two different questions:
//
//   - GET /health (liveness): is the process able to answer at all? It
//     stays 200 while the server sheds. Tying liveness to overload makes
//     an orchestrator restart busy instances, which moves their load to the
//     rest of the fleet and can take the whole fleet down.
//   - GET /ready (readiness): should a load balancer send new traffic
//     here? It turns 503 when the share of shed requests over a short
//     window reaches a threshold, so the balancer sends less, and comes back
//     after a quiet window.
//
// Author: Animesh Kumar Dubey

package shedding

import (
	"sync"
	"time"
)

// Readiness tracks the share of shed requests over a sliding window.
// Safe for concurrent use.
type Readiness struct {
	threshold  float64
	minSamples float64
	bucket     time.Duration
	clock      Clock
	mu         sync.Mutex
	served     []float64
	shed       []float64
	current    int64
}

// NewReadiness reports not ready while at least threshold of the requests
// in the last window were shed (and the window holds minSamples or more).
func NewReadiness(threshold float64, minSamples int, window time.Duration, buckets int, clock Clock) *Readiness {
	if buckets < 1 {
		buckets = 1
	}
	return &Readiness{threshold: threshold, minSamples: float64(minSamples), bucket: window / time.Duration(buckets),
		clock: clockOrReal(clock), served: make([]float64, buckets), shed: make([]float64, buckets), current: -1}
}

func (r *Readiness) roll() int {
	idx := r.clock.Now().Sub(Epoch).Nanoseconds() / r.bucket.Nanoseconds()
	n := int64(len(r.served))
	switch {
	case r.current < 0:
	case idx-r.current >= n:
		for i := range r.served {
			r.served[i], r.shed[i] = 0, 0
		}
	default:
		for i := r.current + 1; i <= idx; i++ {
			j := ((i % n) + n) % n
			r.served[j], r.shed[j] = 0, 0
		}
	}
	if idx > r.current {
		r.current = idx
	}
	return int(((r.current % n) + n) % n)
}

// Record counts one request, shed or not.
func (r *Readiness) Record(shed bool) {
	r.mu.Lock()
	defer r.mu.Unlock()
	i := r.roll()
	if shed {
		r.shed[i]++
	} else {
		r.served[i]++
	}
}

// ShedRatio is the share of shed requests in the window (0 with no traffic).
func (r *Readiness) ShedRatio() (ratio, samples float64) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.roll()
	var served, shed float64
	for i := range r.served {
		served += r.served[i]
		shed += r.shed[i]
	}
	if served+shed == 0 {
		return 0, 0
	}
	return shed / (served + shed), served + shed
}

// Ready reports whether a load balancer should send new traffic here.
func (r *Readiness) Ready() bool {
	ratio, n := r.ShedRatio()
	return n < r.minSamples || ratio < r.threshold
}
