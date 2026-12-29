// Concurrency limits for the stage that writes to the slow sink: how many
// writes may be in flight at once.
//
// A static limit has to be right for the sink as it is today. Too low and
// the sink is idle while messages wait; too high and the extra writes queue
// inside the sink, where they add latency, hold memory and, for a real
// database, cause contention that lowers its throughput (congestion
// collapse). And the right number changes: the sink slows down during a
// compaction, a failover or a noisy neighbour.
//
// Adaptive limits find the number from latency, the idea behind Netflix's
// concurrency-limits library (which in turn borrows from TCP Vegas):
//
//   - VegasLimit estimates the queue inside the sink as
//     limit x (1 - minRTT / RTT): with no queue every write takes about
//     minRTT. It grows the limit while that estimate is small and shrinks
//     it when it is large, so it settles a few writes above the sink's
//     real parallelism. This version keeps the lowest RTT it ever saw and
//     never forgets it: when every write gets slower for good, it takes the
//     new normal for a queue and stays too low. Netflix's VegasLimit measures
//     the minimum again from time to time.
//   - GradientLimit compares a short-term RTT with a long-term average
//     and multiplies the limit by their ratio (clamped to 0.5..1), then
//     adds a small queue allowance so it keeps probing upwards.
//
// Every type here is plain arithmetic on the samples passed in (no clock),
// so the simulation and the real pipeline drive the same code.
//
// Author: Animesh Kumar Dubey

package backpressure

import (
	"fmt"
	"math"
	"sync"
	"time"
)

// RTTSample is the outcome of one write.
type RTTSample struct {
	RTT      time.Duration
	Inflight int  // writes in flight when this one was started
	Dropped  bool // timed out or refused by the sink
}

// Limit is a concurrency limit that may change with every sample.
type Limit interface {
	Name() string
	Current() int
	Update(s RTTSample)
}

// StaticLimit never moves.
type StaticLimit struct{ N int }

func (l *StaticLimit) Name() string     { return fmt.Sprintf("static %d", l.N) }
func (l *StaticLimit) Current() int     { return l.N }
func (l *StaticLimit) Update(RTTSample) {}

// log10Root is max(1, floor(log10(x))), the step size Netflix's VegasLimit
// uses so that the limit moves faster when it is large.
func log10Root(x float64) float64 { return math.Max(1, math.Floor(math.Log10(math.Max(x, 1)))) }

// VegasLimit is a delay-based limit after TCP Vegas.
type VegasLimit struct {
	limit    float64
	Min, Max float64
	minRTT   time.Duration
	// Alpha and Beta are the queue estimates (in writes, per log10 step)
	// below which the limit grows and above which it shrinks.
	Alpha, Beta float64
}

// NewVegasLimit starts at initial and stays within [1, max].
func NewVegasLimit(initial, max int) *VegasLimit {
	return &VegasLimit{limit: float64(initial), Min: 1, Max: float64(max), Alpha: 3, Beta: 6}
}

func (l *VegasLimit) Name() string          { return "vegas" }
func (l *VegasLimit) Current() int          { return int(l.limit) }
func (l *VegasLimit) MinRTT() time.Duration { return l.minRTT }

// QueueEstimate is the writes the limit believes are queued in the sink
// for a sample of rtt.
func (l *VegasLimit) QueueEstimate(rtt time.Duration) float64 {
	if l.minRTT <= 0 || rtt <= 0 {
		return 0
	}
	return math.Ceil(l.limit * (1 - float64(l.minRTT)/float64(rtt)))
}

func (l *VegasLimit) Update(s RTTSample) {
	if s.RTT <= 0 {
		return
	}
	if l.minRTT == 0 || s.RTT < l.minRTT {
		l.minRTT = s.RTT
	}
	step := log10Root(l.limit)
	next := l.limit
	switch q := l.QueueEstimate(s.RTT); {
	case s.Dropped:
		next = l.limit - step
	case float64(s.Inflight)*2 < l.limit:
		// The writer is not using the limit (too few messages): growing
		// it would learn nothing.
		return
	case q <= step:
		next = l.limit + l.Beta*step
	case q < l.Alpha*step:
		next = l.limit + step
	case q > l.Beta*step:
		next = l.limit - step
	}
	l.limit = math.Max(l.Min, math.Min(l.Max, next))
}

// GradientLimit is a limit after Netflix's Gradient2Limit.
type GradientLimit struct {
	limit     float64
	Min, Max  float64
	Tolerance float64 // how much the short RTT may exceed the long one before shrinking (1.5)
	QueueSize float64 // added every update so the limit keeps probing (4)
	Smoothing float64 // weight of the new value (0.2)
	long      float64 // long-term RTT average, seconds
	short     float64 // short-term RTT average, seconds
	n         int
	longN     int
	shortN    int
}

// NewGradientLimit starts at initial and stays within [1, max].
func NewGradientLimit(initial, max int) *GradientLimit {
	return &GradientLimit{limit: float64(initial), Min: 1, Max: float64(max), Tolerance: 1.5, QueueSize: 4,
		Smoothing: 0.2, longN: 600, shortN: 10}
}

func (l *GradientLimit) Name() string { return "gradient" }
func (l *GradientLimit) Current() int { return int(l.limit) }

// RTTs returns the short and long averages in seconds.
func (l *GradientLimit) RTTs() (short, long float64) { return l.short, l.long }

func ewma(avg, x float64, n, window int) float64 {
	if n <= 1 {
		return x
	}
	w := 2 / (float64(min(n, window)) + 1)
	return avg*(1-w) + x*w
}

func (l *GradientLimit) Update(s RTTSample) {
	if s.RTT <= 0 {
		return
	}
	x := s.RTT.Seconds()
	l.n++
	l.short = ewma(l.short, x, l.n, l.shortN)
	l.long = ewma(l.long, x, l.n, l.longN)
	// After a long slow period the long average has learned the slow RTT
	// as normal; pull it down when the short one is much faster again.
	if l.long/l.short > 2 {
		l.long *= 0.95
	}
	if float64(s.Inflight) < l.limit/2 && !s.Dropped {
		return
	}
	gradient := math.Max(0.5, math.Min(1, l.Tolerance*l.long/l.short))
	if s.Dropped {
		gradient = 0.5
	}
	next := l.limit*gradient + l.QueueSize
	next = l.limit*(1-l.Smoothing) + next*l.Smoothing
	l.limit = math.Max(l.Min, math.Min(l.Max, next))
}

// WindowedLimit feeds its inner limit one aggregated sample per window of
// Samples writes (average RTT, highest in-flight count, dropped if any
// was), instead of one update per write. Updating on every write reacts
// to samples from writes that started under an older limit and makes the
// limit swing; Netflix's library wraps its limits in a windowed limit for
// the same reason.
type WindowedLimit struct {
	Inner   Limit
	Samples int
	n       int
	sum     time.Duration
	maxIn   int
	dropped bool
}

// NewWindowedLimit wraps inner with a window of samples writes.
func NewWindowedLimit(inner Limit, samples int) *WindowedLimit {
	if samples < 1 {
		samples = 1
	}
	return &WindowedLimit{Inner: inner, Samples: samples}
}

func (w *WindowedLimit) Name() string { return w.Inner.Name() }
func (w *WindowedLimit) Current() int { return w.Inner.Current() }

func (w *WindowedLimit) Update(s RTTSample) {
	if s.RTT <= 0 {
		return
	}
	w.n++
	w.sum += s.RTT
	w.maxIn = max(w.maxIn, s.Inflight)
	w.dropped = w.dropped || s.Dropped
	if w.n < w.Samples {
		return
	}
	w.Inner.Update(RTTSample{RTT: w.sum / time.Duration(w.n), Inflight: w.maxIn, Dropped: w.dropped})
	w.n, w.sum, w.maxIn, w.dropped = 0, 0, 0, false
}

// NewLimit builds a limit by name: static, vegas or gradient. It refuses a
// limit below 1: with no write in flight there is no RTT either, so not
// even an adaptive limit would ever get away from 0.
func NewLimit(kind string, initial, max int) (Limit, error) {
	if initial < 1 {
		return nil, fmt.Errorf("concurrency limit %d: want at least 1", initial)
	}
	if kind != "static" && initial > max {
		return nil, fmt.Errorf("concurrency limit %d is over its maximum of %d", initial, max)
	}
	switch kind {
	case "static":
		return &StaticLimit{N: initial}, nil
	case "vegas":
		return NewVegasLimit(initial, max), nil
	case "gradient":
		return NewGradientLimit(initial, max), nil
	}
	return nil, fmt.Errorf("unknown limit %q (want static, vegas or gradient)", kind)
}

// Limiter admits work while fewer than Limit().Current() are in flight.
// Safe for concurrent use.
type Limiter struct {
	mu       sync.Mutex
	limit    Limit
	inflight int
	owed     int // timed-out writes waiting for a slot again
	peak     int
	acquired uint64
	refused  uint64
	changed  chan struct{}
}

// NewLimiter wraps a limit.
func NewLimiter(l Limit) *Limiter { return &Limiter{limit: l, changed: make(chan struct{})} }

// TryAcquire takes a slot if one is free and returns the in-flight count
// at that moment (to pass back to Release). While a timed-out write waits
// for a slot (see Retry) it refuses: old work goes first, or each timeout
// would let one more message in behind the ones that are stuck.
func (l *Limiter) TryAcquire() (int, bool) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.owed > 0 || l.inflight >= l.limit.Current() {
		l.refused++
		return l.inflight, false
	}
	l.inflight++
	l.acquired++
	if l.inflight > l.peak {
		l.peak = l.inflight
	}
	return l.inflight, true
}

// Wait returns a channel closed on the next Release (for blocking callers).
func (l *Limiter) Wait() <-chan struct{} {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.changed
}

// Release frees a slot and feeds the write's outcome to the limit.
func (l *Limiter) Release(inflightAtStart int, rtt time.Duration, dropped bool) {
	l.mu.Lock()
	l.inflight--
	l.limit.Update(RTTSample{RTT: rtt, Inflight: inflightAtStart, Dropped: dropped})
	close(l.changed)
	l.changed = make(chan struct{})
	l.mu.Unlock()
}

// Retry reports a write that timed out and will be tried again. The limit
// learns of the timeout (it shrinks); the write keeps its slot if it still
// fits under the new limit (true, with the in-flight count for Release).
// Otherwise it loses the slot and must call TryReacquire until that works.
func (l *Limiter) Retry(inflightAtStart int, rtt time.Duration) (int, bool) {
	l.mu.Lock()
	defer l.mu.Unlock()
	l.limit.Update(RTTSample{RTT: rtt, Inflight: inflightAtStart, Dropped: true})
	if l.inflight <= l.limit.Current() {
		return l.inflight, true
	}
	l.inflight--
	l.owed++
	return 0, false
}

// TryReacquire is TryAcquire for a write that lost its slot in Retry.
func (l *Limiter) TryReacquire() (int, bool) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.inflight >= l.limit.Current() {
		return l.inflight, false
	}
	l.inflight++
	l.owed--
	if l.owed == 0 {
		// New work may go on if there is still room.
		close(l.changed)
		l.changed = make(chan struct{})
	}
	return l.inflight, true
}

// Abort frees a slot taken by TryAcquire that was never used for a write
// (no sample is recorded).
func (l *Limiter) Abort() {
	l.mu.Lock()
	l.inflight--
	l.acquired--
	close(l.changed)
	l.changed = make(chan struct{})
	l.mu.Unlock()
}

// Current is the limit now.
func (l *Limiter) Current() int {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.limit.Current()
}

// Inflight is the writes in flight now.
func (l *Limiter) Inflight() int {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.inflight
}

// Name is the limit's name.
func (l *Limiter) Name() string { return l.limit.Name() }

// LimiterStats are a limiter's totals.
type LimiterStats struct {
	Limit        string `json:"limit"`
	Current      int    `json:"current"`
	Inflight     int    `json:"inflight"`
	RetryWaiting int    `json:"retry_waiting"` // timed out, waiting for a slot again
	PeakInflight int    `json:"peak_inflight"`
	Acquired     uint64 `json:"acquired"`
	Refused      uint64 `json:"refused"`
}

// Stats returns the totals.
func (l *Limiter) Stats() LimiterStats {
	l.mu.Lock()
	defer l.mu.Unlock()
	return LimiterStats{Limit: l.limit.Name(), Current: l.limit.Current(), Inflight: l.inflight, RetryWaiting: l.owed, PeakInflight: l.peak,
		Acquired: l.acquired, Refused: l.refused}
}

// SetLongWindow sets how many updates the long-term RTT average spans.
func (l *GradientLimit) SetLongWindow(n int) {
	if n > 1 {
		l.longN = n
	}
}
