// Load shedding for the dinner-rush spike.
//
// Every route has a priority class. Critical: placing and cancelling
// orders, restaurant tablet actions, rider actions and location (money and
// food in motion). Normal: search, menus, quotes, order status, tracking.
// Optional: recommendations, "people also ordered", reviews. Each class may
// use only a share of the node's concurrency limit, so when the node is
// full the optional requests are refused first (fast 503), then the normal
// ones, and the critical path keeps the last 15% of the capacity for itself.
// While shedding, the node also degrades: tracking answers ask clients to
// poll less often, which removes load at the source.
//
// See ../../scalability/load-shedding/ for the full treatment (queues,
// CoDel, client throttling); this is the small version a product team
// would add on top of it.
//
// Author: Animesh Kumar Dubey

package delivery

import (
	"sync"
	"time"
)

// Class is a request priority class.
type Class string

// Priority classes.
const (
	Critical Class = "critical"
	Normal   Class = "normal"
	Optional Class = "optional"
)

// Shedder admits requests by class under a concurrency limit.
type Shedder struct {
	mu         sync.Mutex
	Limit      int
	Share      map[Class]float64
	Enabled    bool
	inflight   int
	lastShed   time.Time
	clock      Clock
	DegradeFor time.Duration
	Admitted   map[Class]int
	ShedCount  map[Class]int
}

// NewShedder creates a shedder: optional may use 50% of limit, normal 85%,
// critical 100%. enabled=false admits everything (the baseline).
func NewShedder(limit int, enabled bool, clock Clock) *Shedder {
	return &Shedder{Limit: limit, Enabled: enabled, clock: clockOrReal(clock), DegradeFor: 10 * time.Second,
		Share:    map[Class]float64{Critical: 1.0, Normal: 0.85, Optional: 0.5},
		Admitted: map[Class]int{}, ShedCount: map[Class]int{}}
}

// Admit reserves a slot for a request of class c, or refuses it.
func (s *Shedder) Admit(c Class) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.Enabled && float64(s.inflight) >= s.Share[c]*float64(s.Limit) {
		s.ShedCount[c]++
		s.lastShed = s.clock.Now()
		return false
	}
	s.inflight++
	s.Admitted[c]++
	return true
}

// Done frees the slot of an admitted request.
func (s *Shedder) Done() {
	s.mu.Lock()
	s.inflight--
	s.mu.Unlock()
}

// InFlight returns requests in progress.
func (s *Shedder) InFlight() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.inflight
}

// Degraded reports whether the node shed recently.
func (s *Shedder) Degraded() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return !s.lastShed.IsZero() && s.clock.Now().Sub(s.lastShed) < s.DegradeFor
}

// TokenBucket rate limiter per key (customer), on an injected clock.
type TokenBucket struct {
	mu      sync.Mutex
	Rate    float64 // tokens per second
	Burst   float64
	clock   Clock
	buckets map[string]*bucket
	swept   time.Time
}

type bucket struct {
	tokens float64
	at     time.Time
}

// NewTokenBucket creates a per-key limiter.
func NewTokenBucket(rate, burst float64, clock Clock) *TokenBucket {
	return &TokenBucket{Rate: rate, Burst: burst, clock: clockOrReal(clock), buckets: map[string]*bucket{}}
}

// sweepLocked forgets the buckets that are full again: a new bucket starts
// full, so nothing is lost, and the map holds only recent customers. It runs
// at most once per time a bucket takes to fill.
func (t *TokenBucket) sweepLocked(now time.Time) {
	fill := time.Duration(t.Burst / t.Rate * float64(time.Second))
	if now.Sub(t.swept) < fill {
		return
	}
	t.swept = now
	for k, b := range t.buckets {
		if b.tokens+now.Sub(b.at).Seconds()*t.Rate >= t.Burst {
			delete(t.buckets, k)
		}
	}
}

// Allow takes one token for key; when empty it returns the wait until the
// next token.
func (t *TokenBucket) Allow(key string) (bool, time.Duration) {
	t.mu.Lock()
	defer t.mu.Unlock()
	now := t.clock.Now()
	t.sweepLocked(now)
	b, ok := t.buckets[key]
	if !ok {
		b = &bucket{tokens: t.Burst, at: now}
		t.buckets[key] = b
	}
	b.tokens += now.Sub(b.at).Seconds() * t.Rate
	if b.tokens > t.Burst {
		b.tokens = t.Burst
	}
	b.at = now
	if b.tokens >= 1 {
		b.tokens--
		return true, 0
	}
	return false, time.Duration((1 - b.tokens) / t.Rate * float64(time.Second))
}
