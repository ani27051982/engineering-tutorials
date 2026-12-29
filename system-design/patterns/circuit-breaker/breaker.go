// The circuit breaker: closed, open and half-open, with a sliding window by
// count or by time, failure-rate and slow-call-rate thresholds, a minimum
// number of calls, a limit on half-open probes and an open duration that
// grows exponentially while the dependency keeps failing.
//
// Author: Animesh Kumar Dubey

package breaker

import (
	"context"
	"errors"
	"fmt"
	"math"
	"math/rand/v2"
	"slices"
	"sync"
	"time"
)

// State is the breaker's mode.
type State int

// The three states.
const (
	// Closed: calls pass through and their outcomes fill the window.
	Closed State = iota
	// Open: calls are rejected at once, without touching the dependency.
	Open
	// HalfOpen: a few probe calls pass through to test the dependency.
	HalfOpen
)

// AllStates lists the states in a stable order (for metrics).
var AllStates = []State{Closed, Open, HalfOpen}

// String returns closed, open or half_open (the spelling used in metrics).
func (s State) String() string {
	switch s {
	case Closed:
		return "closed"
	case Open:
		return "open"
	case HalfOpen:
		return "half_open"
	}
	return fmt.Sprintf("state(%d)", int(s))
}

// MarshalText makes states readable in JSON.
func (s State) MarshalText() ([]byte, error) { return []byte(s.String()), nil }

// WindowKind picks the sliding window.
type WindowKind int

// The two windows.
const (
	// CountBased remembers the last WindowSize calls.
	CountBased WindowKind = iota
	// TimeBased remembers the last WindowSize buckets of BucketWidth each.
	TimeBased
)

// String returns count or time.
func (k WindowKind) String() string {
	if k == TimeBased {
		return "time"
	}
	return "count"
}

// ErrOpen matches (with errors.Is) every error returned when the breaker
// rejects a call, whether it is open or half-open with all probes in flight.
var ErrOpen = errors.New("circuit breaker rejected the call")

// ErrInvalidConfig is returned by New for a config that cannot work.
var ErrInvalidConfig = errors.New("circuit breaker: invalid config")

// errAbandoned is recorded when a guarded function panics, so the permit
// (and a half-open probe slot) is never leaked.
var errAbandoned = errors.New("circuit breaker: call panicked")

// RejectedError is the error for a rejected call. errors.Is(err, ErrOpen)
// is true for it.
type RejectedError struct {
	Breaker    string
	State      State
	RetryAfter time.Duration // how long until the breaker lets a probe through (0 when half-open)
}

func (e *RejectedError) Error() string {
	if e.State == HalfOpen {
		return fmt.Sprintf("circuit breaker %q is half-open and every probe slot is taken", e.Breaker)
	}
	return fmt.Sprintf("circuit breaker %q is open (next probe in %s)", e.Breaker, e.RetryAfter)
}

// Is makes errors.Is(err, ErrOpen) work.
func (e *RejectedError) Is(target error) bool { return target == ErrOpen }

// IsRejected reports whether err is a breaker rejection.
func IsRejected(err error) bool { return errors.Is(err, ErrOpen) }

// notAFailure marks an error that the breaker must not count as a failure.
type notAFailure struct{ err error }

func (n notAFailure) Error() string { return n.err.Error() }
func (n notAFailure) Unwrap() error { return n.err }

// NotAFailure wraps err so that the breaker counts the call as a success: use
// it for answers that prove the dependency is healthy even though the call
// failed, such as 404 Not Found or 400 Bad Request.
func NotAFailure(err error) error {
	if err == nil {
		return nil
	}
	return notAFailure{err}
}

// DefaultIsFailure counts every error except context.Canceled (the caller
// gave up, which says nothing about the dependency) and errors wrapped with
// NotAFailure. A deadline (timeout) is a failure. A cancelled call is not a
// success either: see Permit.Record.
func DefaultIsFailure(err error) bool {
	if err == nil {
		return false
	}
	var n notAFailure
	if errors.As(err, &n) {
		return false
	}
	if errors.Is(err, context.Canceled) && !errors.Is(err, context.DeadlineExceeded) {
		return false
	}
	return true
}

// isCanceled reports whether err only says that the caller gave up.
func isCanceled(err error) bool {
	var n notAFailure
	return errors.Is(err, context.Canceled) && !errors.Is(err, context.DeadlineExceeded) && !errors.As(err, &n)
}

// EventKind says what an Event reports.
type EventKind string

// Event kinds.
const (
	EventSuccess    EventKind = "success"    // a permitted call succeeded
	EventFailure    EventKind = "failure"    // a permitted call failed
	EventRejected   EventKind = "rejected"   // a call was not permitted
	EventLate       EventKind = "late"       // a result from an earlier state, ignored
	EventCanceled   EventKind = "canceled"   // the caller gave up before the call was slow: no outcome
	EventTransition EventKind = "transition" // the state changed
)

// Event is passed to Config.OnEvent for metrics and logs.
type Event struct {
	Breaker string
	Kind    EventKind
	At      time.Time
	Slow    bool // success or failure that took at least SlowCallDuration
	From    State
	To      State
	Reason  string        // transitions: failure_rate, slow_call_rate, open_elapsed, probes_passed, probe_failed, probe_slow, probe_timeout
	OpenFor time.Duration // transitions to Open: how long it stays open
	Stats   Stats         // transitions: window (or probe) totals that caused it
}

// Config configures a Breaker. DefaultConfig returns sensible values.
type Config struct {
	// Name labels metrics and errors.
	Name string
	// Window picks the sliding window; WindowSize is the number of calls
	// (CountBased) or of buckets of BucketWidth (TimeBased).
	Window      WindowKind
	WindowSize  int
	BucketWidth time.Duration
	// MinimumCalls: the rates are not evaluated until the window holds this
	// many calls, so 1 failure out of 1 call does not open the breaker.
	MinimumCalls int
	// FailureRateThreshold opens the breaker when failures are at least
	// this percentage of the calls in the window (1 to 100).
	FailureRateThreshold float64
	// SlowCallRateThreshold opens it when calls that took at least
	// SlowCallDuration are at least this percentage (0 disables it). A
	// dependency that answers in 900 ms instead of 20 ms is not failing,
	// but it ties up every caller, so it should open the breaker too.
	SlowCallRateThreshold float64
	SlowCallDuration      time.Duration
	// HalfOpenProbes is how many calls may pass through while half-open;
	// the rest are rejected until the probes have answered. 1 is the
	// classic breaker; a few probes give a better sample; many probes
	// would send a recovering dependency a burst it may not survive.
	HalfOpenProbes int
	// HalfOpenMaxWait trips the breaker again if a probe has not answered
	// this long after it was sent (a leaked probe must not leave it stuck
	// half-open). 0 means 60 s.
	HalfOpenMaxWait time.Duration
	// OpenDuration is how long the breaker stays open the first time.
	// Each time it opens again without closing in between, the duration
	// is multiplied by OpenBackoff, up to MaxOpenDuration.
	OpenDuration    time.Duration
	MaxOpenDuration time.Duration
	OpenBackoff     float64
	// OpenJitter shortens each open duration by a random 0 to OpenJitter
	// share (0.2 = up to 20%), so many client instances that opened at the
	// same moment do not all probe at the same moment. Rand is its random
	// source, used by this breaker alone; nil means the global one.
	OpenJitter float64
	Rand       *rand.Rand
	// Clock is read for every decision; nil means the wall clock.
	Clock Clock
	// IsFailure classifies errors; nil means DefaultIsFailure.
	IsFailure func(error) bool
	// OnEvent is called (outside the breaker's lock) for every call,
	// rejection and state change.
	OnEvent func(Event)
}

// DefaultConfig returns a count-based breaker: the last 50 calls, at least
// 20 calls, open at 50% failures or 50% calls slower than 500 ms, 3
// half-open probes, open for 1 s doubling up to 30 s.
func DefaultConfig(name string) Config {
	return Config{
		Name:                  name,
		Window:                CountBased,
		WindowSize:            50,
		BucketWidth:           time.Second,
		MinimumCalls:          20,
		FailureRateThreshold:  50,
		SlowCallRateThreshold: 50,
		SlowCallDuration:      500 * time.Millisecond,
		HalfOpenProbes:        3,
		HalfOpenMaxWait:       60 * time.Second,
		OpenDuration:          time.Second,
		MaxOpenDuration:       30 * time.Second,
		OpenBackoff:           2,
	}
}

// DefaultTimeConfig is DefaultConfig with a time window of 10 buckets of 1 s.
func DefaultTimeConfig(name string) Config {
	c := DefaultConfig(name)
	c.Window = TimeBased
	c.WindowSize = 10
	c.BucketWidth = time.Second
	return c
}

// Counters are totals since the breaker was created.
type Counters struct {
	Successes int `json:"successes"`
	Failures  int `json:"failures"`
	Slow      int `json:"slow"`
	Rejected  int `json:"rejected"`
	Late      int `json:"late"`
	Canceled  int `json:"canceled"`
	Opens     int `json:"opens"`
}

// Snapshot is a consistent view of a breaker, for /breakers and tests.
type Snapshot struct {
	Name             string        `json:"name"`
	State            State         `json:"state"`
	Window           string        `json:"window"`
	Stats            Stats         `json:"stats"`
	FailureRatePct   float64       `json:"failure_rate_pct"`
	SlowRatePct      float64       `json:"slow_rate_pct"`
	RetryAfter       time.Duration `json:"retry_after_ns"`
	ConsecutiveOpens int           `json:"consecutive_opens"`
	ProbesInFlight   int           `json:"probes_in_flight"`
	Counters         Counters      `json:"counters"`
}

// Breaker guards calls to one dependency (or one endpoint of it). It is
// safe for concurrent use.
type Breaker struct {
	cfg   Config
	clock Clock

	mu               sync.Mutex
	state            State
	gen              uint64 // bumped on every transition; permits from older generations are "late"
	window           Window
	openUntil        time.Time
	consecutiveOpens int
	probesOut        []time.Time // when each unanswered probe was sent, oldest first
	probesIssued     int
	probeResults     int
	probeFailures    int
	probeSlow        int
	counters         Counters
}

// New validates cfg and creates a closed breaker.
func New(cfg Config) (*Breaker, error) {
	switch {
	case cfg.WindowSize < 1:
		return nil, fmt.Errorf("%w: WindowSize must be at least 1", ErrInvalidConfig)
	case cfg.MinimumCalls < 1:
		return nil, fmt.Errorf("%w: MinimumCalls must be at least 1", ErrInvalidConfig)
	case cfg.Window == CountBased && cfg.MinimumCalls > cfg.WindowSize:
		return nil, fmt.Errorf("%w: MinimumCalls %d is more than the %d calls the window can hold, so it would never open",
			ErrInvalidConfig, cfg.MinimumCalls, cfg.WindowSize)
	case cfg.FailureRateThreshold <= 0 || cfg.FailureRateThreshold > 100:
		return nil, fmt.Errorf("%w: FailureRateThreshold must be in (0, 100]", ErrInvalidConfig)
	case cfg.SlowCallRateThreshold < 0 || cfg.SlowCallRateThreshold > 100:
		return nil, fmt.Errorf("%w: SlowCallRateThreshold must be in [0, 100]", ErrInvalidConfig)
	case cfg.HalfOpenProbes < 1:
		return nil, fmt.Errorf("%w: HalfOpenProbes must be at least 1", ErrInvalidConfig)
	case cfg.OpenDuration <= 0:
		return nil, fmt.Errorf("%w: OpenDuration must be positive", ErrInvalidConfig)
	case cfg.OpenJitter < 0 || cfg.OpenJitter >= 1:
		return nil, fmt.Errorf("%w: OpenJitter must be in [0, 1)", ErrInvalidConfig)
	}
	if cfg.MaxOpenDuration < cfg.OpenDuration {
		cfg.MaxOpenDuration = cfg.OpenDuration
	}
	if cfg.OpenBackoff < 1 {
		cfg.OpenBackoff = 1
	}
	if cfg.HalfOpenMaxWait <= 0 {
		cfg.HalfOpenMaxWait = 60 * time.Second
	}
	if cfg.IsFailure == nil {
		cfg.IsFailure = DefaultIsFailure
	}
	b := &Breaker{cfg: cfg, clock: clockOrReal(cfg.Clock)}
	if cfg.Window == TimeBased {
		b.window = NewTimeWindow(cfg.WindowSize, cfg.BucketWidth)
	} else {
		b.window = NewCountWindow(cfg.WindowSize)
	}
	return b, nil
}

// MustNew is New that panics on an invalid config (for examples and tests).
func MustNew(cfg Config) *Breaker {
	b, err := New(cfg)
	if err != nil {
		panic(err)
	}
	return b
}

// Name returns the configured name.
func (b *Breaker) Name() string { return b.cfg.Name }

// Config returns the effective configuration.
func (b *Breaker) Config() Config { return b.cfg }

// Permit is the right to make one call. Report its outcome exactly once
// with Done or Record; extra reports are ignored.
type Permit struct {
	b     *Breaker
	gen   uint64
	start time.Time
	probe bool
	once  sync.Once
}

// Probe reports whether this permit is a half-open probe.
func (p *Permit) Probe() bool { return p.probe }

// Done records the outcome, measuring the duration on the breaker's clock.
func (p *Permit) Done(err error) {
	p.Record(err, p.b.clock.Now().Sub(p.start))
}

// Record records the outcome with an explicit duration (the simulation
// knows the duration of a call better than the clock does).
//
// A call that the caller cancelled proves nothing: it is not put in the
// window, and a probe gives its slot back. The exception is a call that had
// already waited SlowCallDuration when it was cancelled. That it was slow is
// known, so it counts as a slow call (if the slow-call check is on).
func (p *Permit) Record(err error, d time.Duration) {
	p.once.Do(func() {
		failed := p.b.cfg.IsFailure(err)
		p.b.record(p, failed, !failed && isCanceled(err), d)
	})
}

// Acquire asks to make a call. It returns a *RejectedError (errors.Is
// ErrOpen) when the breaker is open, or half-open with every probe slot
// taken.
func (b *Breaker) Acquire() (*Permit, error) {
	b.mu.Lock()
	now := b.clock.Now()
	evs := b.advance(now, nil)
	var p *Permit
	var err error
	switch b.state {
	case Closed:
		p = &Permit{b: b, gen: b.gen, start: now}
	case HalfOpen:
		if b.probesIssued < b.cfg.HalfOpenProbes {
			b.probesIssued++
			b.probesOut = append(b.probesOut, now)
			p = &Permit{b: b, gen: b.gen, start: now, probe: true}
		} else {
			err = &RejectedError{Breaker: b.cfg.Name, State: HalfOpen}
		}
	default:
		err = &RejectedError{Breaker: b.cfg.Name, State: Open, RetryAfter: b.openUntil.Sub(now)}
	}
	if err != nil {
		b.counters.Rejected++
		evs = append(evs, Event{Breaker: b.cfg.Name, Kind: EventRejected, At: now})
	}
	b.mu.Unlock()
	b.fire(evs)
	return p, err
}

// Execute runs fn if the breaker permits it and records the outcome. If fn
// panics the call is recorded as a failure (so a half-open probe slot is
// never leaked) and the panic continues.
func (b *Breaker) Execute(ctx context.Context, fn func(context.Context) error) error {
	p, err := b.Acquire()
	if err != nil {
		return err
	}
	finished := false
	defer func() {
		if !finished {
			p.Done(errAbandoned)
		}
	}()
	err = fn(ctx)
	finished = true
	p.Done(err)
	return err
}

// State returns the current state (moving from open to half-open if the
// open duration is over).
func (b *Breaker) State() State {
	b.mu.Lock()
	evs := b.advance(b.clock.Now(), nil)
	s := b.state
	b.mu.Unlock()
	b.fire(evs)
	return s
}

// Snapshot returns a consistent view of the breaker.
func (b *Breaker) Snapshot() Snapshot {
	b.mu.Lock()
	now := b.clock.Now()
	evs := b.advance(now, nil)
	s := Snapshot{
		Name:             b.cfg.Name,
		State:            b.state,
		Window:           b.window.Describe(),
		ConsecutiveOpens: b.consecutiveOpens,
		Counters:         b.counters,
	}
	switch b.state {
	case Closed:
		s.Stats = b.window.Stats(now)
	case HalfOpen:
		s.Stats = Stats{Calls: b.probeResults, Failures: b.probeFailures, Slow: b.probeSlow}
		s.ProbesInFlight = len(b.probesOut)
	case Open:
		s.RetryAfter = b.openUntil.Sub(now)
	}
	s.FailureRatePct = round2(s.Stats.FailureRate())
	s.SlowRatePct = round2(s.Stats.SlowRate())
	b.mu.Unlock()
	b.fire(evs)
	return s
}

func round2(v float64) float64 { return math.Round(v*100) / 100 }

// isClosed reports whether the breaker is closed, without moving it on and so
// without firing events: neither an open nor a half-open breaker closes just
// because time passes.
func (b *Breaker) isClosed() bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.state == Closed
}

// advance moves Open to HalfOpen once the open duration is over, and trips
// a HalfOpen breaker with a probe that never answered. The wait is measured
// from the oldest unanswered probe, not from the start of half-open: with
// rare traffic the first probe may be sent minutes later. Caller holds mu.
func (b *Breaker) advance(now time.Time, evs []Event) []Event {
	switch b.state {
	case Open:
		if !now.Before(b.openUntil) {
			evs = b.transition(now, HalfOpen, "open_elapsed", Stats{}, evs)
		}
	case HalfOpen:
		if len(b.probesOut) > 0 && now.Sub(b.probesOut[0]) >= b.cfg.HalfOpenMaxWait {
			evs = b.trip(now, "probe_timeout", Stats{Calls: b.probeResults, Failures: b.probeFailures, Slow: b.probeSlow}, evs)
		}
	}
	return evs
}

// record handles one outcome. Results from a permit issued in an earlier
// generation (before the last transition) are ignored: a call that started
// while the breaker was closed and finishes after it opened must not count
// as a half-open probe or as a call of the new closed period. An outcome of
// the current generation is counted before any time limit is checked, so a
// probe that did answer is never thrown away as "never answered".
func (b *Breaker) record(p *Permit, failed, canceled bool, d time.Duration) {
	b.mu.Lock()
	now := b.clock.Now()
	var evs []Event
	if p.gen != b.gen {
		evs = b.advance(now, evs)
	}
	slow := b.cfg.SlowCallDuration > 0 && d >= b.cfg.SlowCallDuration
	kind := EventSuccess
	if failed {
		kind = EventFailure
	}
	if p.gen != b.gen {
		b.counters.Late++
		evs = append(evs, Event{Breaker: b.cfg.Name, Kind: EventLate, At: now, Slow: slow})
		b.mu.Unlock()
		b.fire(evs)
		return
	}
	if p.probe {
		if i := slices.Index(b.probesOut, p.start); i >= 0 {
			b.probesOut = slices.Delete(b.probesOut, i, i+1)
		}
	}
	if canceled && !(slow && b.cfg.SlowCallRateThreshold > 0) {
		if p.probe {
			b.probesIssued-- // the slot is free for a probe that gets an answer
		}
		b.counters.Canceled++
		evs = append(evs, Event{Breaker: b.cfg.Name, Kind: EventCanceled, At: now})
		b.mu.Unlock()
		b.fire(evs)
		return
	}
	if failed {
		b.counters.Failures++
	} else {
		b.counters.Successes++
	}
	if slow {
		b.counters.Slow++
	}
	evs = append(evs, Event{Breaker: b.cfg.Name, Kind: kind, At: now, Slow: slow})
	switch b.state {
	case Closed:
		b.window.Record(now, failed, slow)
		st := b.window.Stats(now)
		if st.Calls >= b.cfg.MinimumCalls {
			if st.FailureRate() >= b.cfg.FailureRateThreshold {
				evs = b.trip(now, "failure_rate", st, evs)
			} else if b.cfg.SlowCallRateThreshold > 0 && st.SlowRate() >= b.cfg.SlowCallRateThreshold {
				evs = b.trip(now, "slow_call_rate", st, evs)
			}
		}
	case HalfOpen:
		b.probeResults++
		if failed {
			b.probeFailures++
		}
		if slow {
			b.probeSlow++
		}
		n := float64(b.cfg.HalfOpenProbes)
		st := Stats{Calls: b.probeResults, Failures: b.probeFailures, Slow: b.probeSlow}
		// Decide as early as the outcome is certain: once the failures
		// alone reach the threshold share of all probes, the remaining
		// probes cannot change the verdict, so stop sending them.
		switch {
		case 100*float64(b.probeFailures) >= b.cfg.FailureRateThreshold*n:
			evs = b.trip(now, "probe_failed", st, evs)
		case b.cfg.SlowCallRateThreshold > 0 && 100*float64(b.probeSlow) >= b.cfg.SlowCallRateThreshold*n:
			evs = b.trip(now, "probe_slow", st, evs)
		case b.probeResults >= b.cfg.HalfOpenProbes:
			evs = b.transition(now, Closed, "probes_passed", st, evs)
		}
	}
	b.mu.Unlock()
	b.fire(evs)
}

// trip opens the breaker for the next (exponentially growing) open duration.
func (b *Breaker) trip(now time.Time, reason string, st Stats, evs []Event) []Event {
	b.consecutiveOpens++
	b.counters.Opens++
	d := b.openDuration()
	b.openUntil = now.Add(d)
	evs = b.transition(now, Open, reason, st, evs)
	evs[len(evs)-1].OpenFor = d
	return evs
}

// openDuration returns OpenDuration x OpenBackoff^(consecutive opens - 1),
// capped at MaxOpenDuration and shortened by up to OpenJitter.
func (b *Breaker) openDuration() time.Duration {
	d := float64(b.cfg.OpenDuration) * math.Pow(b.cfg.OpenBackoff, float64(b.consecutiveOpens-1))
	if max := float64(b.cfg.MaxOpenDuration); d > max {
		d = max
	}
	if b.cfg.OpenJitter > 0 {
		random := rand.Float64
		if b.cfg.Rand != nil {
			random = b.cfg.Rand.Float64
		}
		d -= d * b.cfg.OpenJitter * random()
	}
	return time.Duration(d)
}

func (b *Breaker) transition(now time.Time, to State, reason string, st Stats, evs []Event) []Event {
	from := b.state
	b.state = to
	b.gen++
	b.probesOut, b.probesIssued, b.probeResults, b.probeFailures, b.probeSlow = nil, 0, 0, 0, 0
	switch to {
	case Closed:
		b.consecutiveOpens = 0
		b.window.Reset()
	case Open:
		b.window.Reset()
	}
	return append(evs, Event{Breaker: b.cfg.Name, Kind: EventTransition, At: now, From: from, To: to, Reason: reason, Stats: st})
}

func (b *Breaker) fire(evs []Event) {
	if b.cfg.OnEvent == nil {
		return
	}
	for _, e := range evs {
		b.cfg.OnEvent(e)
	}
}
