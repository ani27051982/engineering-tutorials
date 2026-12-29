// Sliding windows that remember recent call outcomes: one by count (the
// last N calls) and one by time (the last N buckets of a fixed duration,
// rolled over lazily). The breaker asks the window for the failure rate
// and slow-call rate after every recorded call.
//
// Author: Animesh Kumar Dubey

package breaker

import (
	"fmt"
	"time"
)

// Stats is what a window currently holds.
type Stats struct {
	Calls    int `json:"calls"`
	Failures int `json:"failures"`
	Slow     int `json:"slow"`
}

// FailureRate returns failures as a percentage of calls (0 with no calls).
func (s Stats) FailureRate() float64 {
	if s.Calls == 0 {
		return 0
	}
	return 100 * float64(s.Failures) / float64(s.Calls)
}

// SlowRate returns slow calls as a percentage of calls (0 with no calls).
func (s Stats) SlowRate() float64 {
	if s.Calls == 0 {
		return 0
	}
	return 100 * float64(s.Slow) / float64(s.Calls)
}

// Window is a sliding window of call outcomes. Implementations are not
// safe for concurrent use; the Breaker holds its lock around them.
type Window interface {
	// Record adds one call outcome observed at now.
	Record(now time.Time, failed, slow bool)
	// Stats returns the totals of the calls still inside the window at now.
	Stats(now time.Time) Stats
	// Reset forgets everything (used when the breaker closes again).
	Reset()
	// Describe is a short human description such as "last 50 calls".
	Describe() string
}

// outcome bits stored per call in the count window.
const (
	bitFailed uint8 = 1 << iota
	bitSlow
)

// CountWindow keeps the outcomes of the last Size calls in a ring buffer
// and running totals, so Record and Stats are O(1).
//
// Its weakness is the time it covers: at 1,000 calls per second the last 50
// calls are 50 ms of history, at 1 call per second they are almost a minute,
// so at low traffic it can hold failures that are long over.
type CountWindow struct {
	buf      []uint8
	next     int
	filled   int
	failures int
	slow     int
}

// NewCountWindow creates a window of the last size calls.
func NewCountWindow(size int) *CountWindow {
	if size < 1 {
		size = 1
	}
	return &CountWindow{buf: make([]uint8, size)}
}

// Record adds an outcome, pushing out the oldest one when full.
func (w *CountWindow) Record(_ time.Time, failed, slow bool) {
	if w.filled == len(w.buf) {
		old := w.buf[w.next]
		if old&bitFailed != 0 {
			w.failures--
		}
		if old&bitSlow != 0 {
			w.slow--
		}
	} else {
		w.filled++
	}
	var v uint8
	if failed {
		v |= bitFailed
		w.failures++
	}
	if slow {
		v |= bitSlow
		w.slow++
	}
	w.buf[w.next] = v
	w.next = (w.next + 1) % len(w.buf)
}

// Stats returns the totals of the calls in the window (time is ignored).
func (w *CountWindow) Stats(time.Time) Stats {
	return Stats{Calls: w.filled, Failures: w.failures, Slow: w.slow}
}

// Reset empties the window.
func (w *CountWindow) Reset() {
	for i := range w.buf {
		w.buf[i] = 0
	}
	w.next, w.filled, w.failures, w.slow = 0, 0, 0, 0
}

// Describe implements Window.
func (w *CountWindow) Describe() string { return fmt.Sprintf("last %d calls", len(w.buf)) }

// bucket is one slice of a TimeWindow. epoch is the absolute bucket number
// (time since the Unix epoch divided by the bucket width); a bucket whose
// epoch is too old is ignored by Stats and cleared by the next Record.
type bucket struct {
	epoch    int64
	calls    int
	failures int
	slow     int
}

// TimeWindow keeps per-bucket totals for the last Buckets x Width of time
// (for example 10 buckets of 1 s), like Hystrix and resilience4j's
// TIME_BASED window. Buckets are rolled over lazily on Record and Stats, so
// an idle breaker costs nothing.
//
// Its weakness is the number of calls it covers: at high traffic a 10 s
// window holds tens of thousands of calls, so a sudden 100% failure takes
// about half the window (5 s) to push the failure rate over 50%.
type TimeWindow struct {
	width   time.Duration
	buckets []bucket
}

// NewTimeWindow creates a window of n buckets of the given width.
func NewTimeWindow(n int, width time.Duration) *TimeWindow {
	if n < 1 {
		n = 1
	}
	if width <= 0 {
		width = time.Second
	}
	w := &TimeWindow{width: width, buckets: make([]bucket, n)}
	w.Reset()
	return w
}

// epochOf rounds down, also for times before 1970 (a test clock often starts
// at the zero time), where plain integer division would round up.
func (w *TimeWindow) epochOf(t time.Time) int64 {
	n, width := t.UnixNano(), int64(w.width)
	e := n / width
	if n%width < 0 {
		e--
	}
	return e
}

// current returns the bucket for now, clearing it if it last held an older epoch.
func (w *TimeWindow) current(now time.Time) *bucket {
	e := w.epochOf(now)
	n := int64(len(w.buckets))
	b := &w.buckets[(e%n+n)%n]
	if b.epoch != e {
		*b = bucket{epoch: e}
	}
	return b
}

// Record adds an outcome to the bucket that covers now.
func (w *TimeWindow) Record(now time.Time, failed, slow bool) {
	b := w.current(now)
	b.calls++
	if failed {
		b.failures++
	}
	if slow {
		b.slow++
	}
}

// Stats sums the buckets that are still inside the window at now. A bucket
// counts only if its epoch is one of the last len(buckets) epochs, so after
// an idle period old outcomes never come back to life.
func (w *TimeWindow) Stats(now time.Time) Stats {
	e := w.epochOf(now)
	oldest := e - int64(len(w.buckets)) + 1
	var s Stats
	for _, b := range w.buckets {
		if b.epoch >= oldest && b.epoch <= e {
			s.Calls += b.calls
			s.Failures += b.failures
			s.Slow += b.slow
		}
	}
	return s
}

// Reset empties the window.
func (w *TimeWindow) Reset() {
	for i := range w.buckets {
		w.buckets[i] = bucket{epoch: -1 << 62}
	}
}

// Describe implements Window.
func (w *TimeWindow) Describe() string {
	return fmt.Sprintf("last %s in %d buckets of %s", time.Duration(len(w.buckets))*w.width, len(w.buckets), w.width)
}
