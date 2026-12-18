// A discrete-event scheduler. Every delay in the cluster (a WAL flush, a
// network hop, a replica replaying records, a lease running out) is an
// event at a time. The simulation runs it on a virtual clock as fast as the
// CPU allows; the HTTP service runs the same events at wall-clock time
// (see Cluster.Pump). Ties are broken by insertion order, so a run with
// the same seed always produces the same history.
//
// Author: Animesh Kumar Dubey

package repl

import (
	"container/heap"
	"time"
)

type event struct {
	at  time.Time
	seq uint64
	fn  func()
}

type eventHeap []*event

func (h eventHeap) Len() int { return len(h) }
func (h eventHeap) Less(i, j int) bool {
	if !h[i].at.Equal(h[j].at) {
		return h[i].at.Before(h[j].at)
	}
	return h[i].seq < h[j].seq
}
func (h eventHeap) Swap(i, j int) { h[i], h[j] = h[j], h[i] }
func (h *eventHeap) Push(x any)   { *h = append(*h, x.(*event)) }
func (h *eventHeap) Pop() any {
	old := *h
	n := len(old)
	e := old[n-1]
	old[n-1] = nil
	*h = old[:n-1]
	return e
}

// Sched is the event queue. It is not safe for concurrent use on its own:
// the cluster calls it under its lock.
type Sched struct {
	h   eventHeap
	seq uint64
	now time.Time
}

// NewSched starts a scheduler at start.
func NewSched(start time.Time) *Sched { return &Sched{now: start} }

// Now returns the time of the event being processed (or the last RunUntil).
func (s *Sched) Now() time.Time { return s.now }

// At schedules fn at t (or now, if t is in the past).
func (s *Sched) At(t time.Time, fn func()) {
	if t.Before(s.now) {
		t = s.now
	}
	s.seq++
	heap.Push(&s.h, &event{at: t, seq: s.seq, fn: fn})
}

// After schedules fn d after now.
func (s *Sched) After(d time.Duration, fn func()) { s.At(s.now.Add(d), fn) }

// Next returns the time of the earliest event.
func (s *Sched) Next() (time.Time, bool) {
	if len(s.h) == 0 {
		return time.Time{}, false
	}
	return s.h[0].at, true
}

// Pending returns the number of queued events.
func (s *Sched) Pending() int { return len(s.h) }

// RunUntil processes every event due at or before t, in order, and leaves
// the clock at t. Events may schedule more events.
func (s *Sched) RunUntil(t time.Time) int {
	n := 0
	for len(s.h) > 0 && !s.h[0].at.After(t) {
		e := heap.Pop(&s.h).(*event)
		if e.at.After(s.now) {
			s.now = e.at
		}
		e.fn()
		n++
	}
	if t.After(s.now) {
		s.now = t
	}
	return n
}
