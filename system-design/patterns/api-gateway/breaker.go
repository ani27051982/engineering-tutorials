// A circuit breaker per upstream, and a bulkhead (a cap on concurrent
// requests per upstream). Together they keep one sick upstream from using
// up the gateway's threads, sockets and memory, so the healthy routes keep
// working.
//
// Breaker states:
//
//	closed    --(5 failures in a row, or >= 50% of the last 20 calls)--> open
//	open      --(OpenFor has passed)-->                                   half-open
//	half-open --(HalfOpenProbes successes)--> closed, --(any failure)--> open
//
// While open the gateway answers 503 at once, without touching the
// upstream, which also gives the upstream room to recover.
//
// Author: Animesh Kumar Dubey

package gateway

import (
	"errors"
	"sync"
	"time"
)

// BreakerState is closed, open or half-open.
type BreakerState int

// Breaker states. The numbers are the values of the gateway_breaker_state gauge.
const (
	Closed BreakerState = iota
	HalfOpen
	Open
)

func (s BreakerState) String() string {
	return [...]string{"closed", "half-open", "open"}[s]
}

// ErrBreakerOpen is returned instead of calling an upstream whose breaker is open.
var ErrBreakerOpen = errors.New("circuit breaker open")

// BreakerConfig tunes a breaker.
type BreakerConfig struct {
	ConsecutiveFailures int           // trip after this many failures in a row
	Window              int           // ... or on FailureRatio over the last Window calls
	MinCalls            int           // calls needed in the window before the ratio counts
	FailureRatio        float64       //
	OpenFor             time.Duration // how long to fail fast before probing
	HalfOpenProbes      int           // successes needed to close again
}

// DefaultBreakerConfig is a reasonable start for an HTTP upstream.
func DefaultBreakerConfig() BreakerConfig {
	return BreakerConfig{ConsecutiveFailures: 5, Window: 20, MinCalls: 10, FailureRatio: 0.5, OpenFor: 5 * time.Second, HalfOpenProbes: 3}
}

// Transition is one state change, kept for tests, logs and the demo.
type Transition struct {
	At     time.Time
	From   BreakerState
	To     BreakerState
	Reason string
}

// Breaker is safe for concurrent use.
type Breaker struct {
	cfg   BreakerConfig
	clock Clock

	mu          sync.Mutex
	state       BreakerState
	consecutive int
	window      []bool // true = failure, ring buffer
	next        int
	filled      int
	openedAt    time.Time
	probing     int // probes in flight while half-open
	probeOK     int
	generation  uint64 // grows with every state change
	transitions []Transition
	onChange    func(Transition)
}

// NewBreaker creates a closed breaker; nil clock means time.Now.
func NewBreaker(cfg BreakerConfig, clock Clock) *Breaker {
	if cfg.Window <= 0 {
		cfg.Window = 1
	}
	if cfg.HalfOpenProbes <= 0 {
		cfg.HalfOpenProbes = 1
	}
	return &Breaker{cfg: cfg, clock: clock.orNow(), window: make([]bool, cfg.Window)}
}

// OnChange registers a callback for every transition (metrics, logs).
func (b *Breaker) OnChange(f func(Transition)) {
	b.mu.Lock()
	b.onChange = f
	b.mu.Unlock()
}

// State returns the current state, moving open to half-open if OpenFor
// has passed.
func (b *Breaker) State() BreakerState {
	b.mu.Lock()
	defer b.mu.Unlock()
	b.tick()
	return b.state
}

// maxTransitions bounds the history: an upstream that stays down adds two
// changes per open period for as long as the gateway runs.
const maxTransitions = 100

// Transitions returns the last state changes, oldest first.
func (b *Breaker) Transitions() []Transition {
	b.mu.Lock()
	defer b.mu.Unlock()
	return append([]Transition(nil), b.transitions...)
}

func (b *Breaker) tick() {
	if b.state == Open && !b.clock().Before(b.openedAt.Add(b.cfg.OpenFor)) {
		b.move(HalfOpen, "open_for elapsed")
	}
}

func (b *Breaker) move(to BreakerState, reason string) {
	t := Transition{At: b.clock(), From: b.state, To: to, Reason: reason}
	b.state = to
	b.generation++
	b.consecutive, b.filled, b.next, b.probing, b.probeOK = 0, 0, 0, 0, 0
	if to == Open {
		b.openedAt = t.At
	}
	if len(b.transitions) == maxTransitions {
		b.transitions = append(b.transitions[:0], b.transitions[1:]...)
	}
	b.transitions = append(b.transitions, t)
	if b.onChange != nil {
		b.onChange(t)
	}
}

// Allow asks permission for one call. Every nil error must be followed by
// exactly one Record or Cancel, with the generation that Allow returned: it
// says in which state of the breaker the call began. A slow call that began
// before the breaker opened and ends while it is half-open is not a probe,
// so its result must neither close nor reopen the breaker.
func (b *Breaker) Allow() (generation uint64, err error) {
	b.mu.Lock()
	defer b.mu.Unlock()
	b.tick()
	switch b.state {
	case Open:
		return 0, ErrBreakerOpen
	case HalfOpen:
		if b.probing+b.probeOK >= b.cfg.HalfOpenProbes {
			return 0, ErrBreakerOpen // enough probes in flight; the rest still fail fast
		}
		b.probing++
	}
	return b.generation, nil
}

// Cancel ends an allowed call that says nothing about the upstream's
// health (the client went away), freeing a half-open probe slot.
func (b *Breaker) Cancel(generation uint64) {
	b.mu.Lock()
	defer b.mu.Unlock()
	if generation == b.generation && b.state == HalfOpen && b.probing > 0 {
		b.probing--
	}
}

// Record reports the outcome of an allowed call. The result of a call that
// began before the last state change is ignored.
func (b *Breaker) Record(generation uint64, success bool) {
	b.mu.Lock()
	defer b.mu.Unlock()
	if generation != b.generation {
		return
	}
	if b.state == HalfOpen {
		if b.probing > 0 {
			b.probing--
		}
		if !success {
			b.move(Open, "probe failed")
			return
		}
		b.probeOK++
		if b.probeOK >= b.cfg.HalfOpenProbes {
			b.move(Closed, "probes succeeded")
		}
		return
	}
	b.window[b.next] = !success
	b.next = (b.next + 1) % len(b.window)
	if b.filled < len(b.window) {
		b.filled++
	}
	if success {
		b.consecutive = 0
		return
	}
	b.consecutive++
	if b.cfg.ConsecutiveFailures > 0 && b.consecutive >= b.cfg.ConsecutiveFailures {
		b.move(Open, "consecutive failures")
		return
	}
	if b.cfg.FailureRatio > 0 && b.filled >= b.cfg.MinCalls {
		fails := 0
		for i := 0; i < b.filled; i++ {
			if b.window[i] {
				fails++
			}
		}
		if float64(fails)/float64(b.filled) >= b.cfg.FailureRatio {
			b.move(Open, "failure ratio")
		}
	}
}

// ErrBulkheadFull is returned when an upstream already has its maximum
// number of requests in flight from this gateway instance.
var ErrBulkheadFull = errors.New("upstream concurrency limit reached")

// Bulkhead caps in-flight calls. It never queues: a full bulkhead fails
// fast, because a queue in front of a slow upstream only adds latency.
type Bulkhead struct {
	mu     sync.Mutex
	max    int
	inUse  int
	denied int
}

// NewBulkhead creates a bulkhead; max <= 0 means unlimited.
func NewBulkhead(max int) *Bulkhead { return &Bulkhead{max: max} }

// TryAcquire takes a slot if one is free.
func (b *Bulkhead) TryAcquire() bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	if b.max > 0 && b.inUse >= b.max {
		b.denied++
		return false
	}
	b.inUse++
	return true
}

// Release frees a slot.
func (b *Bulkhead) Release() {
	b.mu.Lock()
	if b.inUse > 0 {
		b.inUse--
	}
	b.mu.Unlock()
}

// InUse returns the slots taken.
func (b *Bulkhead) InUse() int {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.inUse
}

// Denied returns how many calls were refused.
func (b *Bulkhead) Denied() int {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.denied
}
