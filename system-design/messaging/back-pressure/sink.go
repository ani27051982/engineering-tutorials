// The slow sink of the real pipeline: a stand-in for a database or a
// search index that can do Slots writes at a time, each taking Base. Writes
// beyond Slots wait inside the sink in a FIFO queue, and the more of them
// wait, the slower each write gets (Contention), the way a real database
// slows down under lock and cache contention when it is sent more
// concurrent work than it can do. That is what makes a concurrency limit
// that is too high worse than useless, and what an adaptive limit detects
// from latency.
//
// Author: Animesh Kumar Dubey

package backpressure

import (
	"context"
	"sync"
	"time"
)

// SinkConfig configures a Sink.
type SinkConfig struct {
	Slots      int           // writes it can do at once (default 20)
	Base       time.Duration // time of one write with no queue (default 20 ms)
	Contention float64       // extra time per write: Base x Contention x waiting / Slots (0: none)
	// Sleep waits for d (default: a timer that respects ctx). Tests inject
	// a fake.
	Sleep func(ctx context.Context, d time.Duration) error
}

// SinkStats are the sink's totals.
type SinkStats struct {
	Slots      int     `json:"slots"`
	BaseMs     float64 `json:"base_ms"`
	Busy       int     `json:"busy"`
	Waiting    int     `json:"waiting"`
	Paused     bool    `json:"paused"`
	Writes     uint64  `json:"writes"`
	OutOfOrder uint64  `json:"out_of_order"`
	Aborted    uint64  `json:"aborted"`
}

// Sink is a fake slow store. Safe for concurrent use.
type Sink struct {
	mu         sync.Mutex
	cfg        SinkConfig
	busy       int
	waiting    []chan struct{}
	paused     bool
	writes     uint64
	aborted    uint64
	outOfOrder uint64
	last       map[int]uint64 // partition -> highest seq written
}

// NewSink builds a sink with defaults for zero fields.
func NewSink(cfg SinkConfig) *Sink {
	if cfg.Slots <= 0 {
		cfg.Slots = 20
	}
	if cfg.Base <= 0 {
		cfg.Base = 20 * time.Millisecond
	}
	if cfg.Contention < 0 {
		cfg.Contention = 0
	}
	if cfg.Sleep == nil {
		cfg.Sleep = sleepCtx
	}
	return &Sink{cfg: cfg, last: map[int]uint64{}}
}

func sleepCtx(ctx context.Context, d time.Duration) error {
	t := time.NewTimer(d)
	defer t.Stop()
	select {
	case <-t.C:
		return nil
	case <-ctx.Done():
		return ctx.Err()
	}
}

// grantLocked starts waiting writes while slots are free.
func (s *Sink) grantLocked() {
	for !s.paused && s.busy < s.cfg.Slots && len(s.waiting) > 0 {
		ch := s.waiting[0]
		s.waiting = s.waiting[1:]
		s.busy++
		close(ch)
	}
}

// Write stores m. It waits for a slot (FIFO), then takes Base plus the
// contention penalty, and returns ctx.Err() if ctx ends first (the write
// then did not happen).
func (s *Sink) Write(ctx context.Context, m Message) error {
	s.mu.Lock()
	ch := make(chan struct{})
	s.waiting = append(s.waiting, ch)
	s.grantLocked()
	s.mu.Unlock()
	select {
	case <-ch:
	case <-ctx.Done():
		s.mu.Lock()
		for i, w := range s.waiting {
			if w == ch {
				s.waiting = append(s.waiting[:i], s.waiting[i+1:]...)
				s.aborted++
				s.mu.Unlock()
				return ctx.Err()
			}
		}
		// Granted at the same moment: give the slot back.
		s.busy--
		s.aborted++
		s.grantLocked()
		s.mu.Unlock()
		return ctx.Err()
	}
	s.mu.Lock()
	d := s.serviceTimeLocked()
	s.mu.Unlock()
	err := s.cfg.Sleep(ctx, d)
	s.mu.Lock()
	s.busy--
	if err != nil {
		s.aborted++
	} else {
		s.writes++
		if last, ok := s.last[m.Partition]; ok && m.Seq < last {
			s.outOfOrder++
		} else {
			s.last[m.Partition] = m.Seq
		}
	}
	s.grantLocked()
	s.mu.Unlock()
	return err
}

// ServiceTime is the time a write started with waiting writes queued
// behind the slots takes: base x (1 + contention x waiting / slots).
func ServiceTime(base time.Duration, contention float64, waiting, slots int) time.Duration {
	if slots <= 0 {
		slots = 1
	}
	return time.Duration(float64(base) * (1 + contention*float64(waiting)/float64(slots)))
}

func (s *Sink) serviceTimeLocked() time.Duration {
	return ServiceTime(s.cfg.Base, s.cfg.Contention, len(s.waiting), s.cfg.Slots)
}

// SetSlots changes the sink's parallelism (a slowdown or a recovery).
func (s *Sink) SetSlots(n int) {
	if n < 1 {
		n = 1
	}
	s.mu.Lock()
	s.cfg.Slots = n
	s.grantLocked()
	s.mu.Unlock()
}

// SetBase changes the time of one write.
func (s *Sink) SetBase(d time.Duration) {
	if d <= 0 {
		return
	}
	s.mu.Lock()
	s.cfg.Base = d
	s.mu.Unlock()
}

// Pause stops starting new writes (writes in progress finish). Tests use
// it to fill the pipeline deterministically.
func (s *Sink) Pause() {
	s.mu.Lock()
	s.paused = true
	s.mu.Unlock()
}

// Resume starts writes again.
func (s *Sink) Resume() {
	s.mu.Lock()
	s.paused = false
	s.grantLocked()
	s.mu.Unlock()
}

// Stats returns the totals.
func (s *Sink) Stats() SinkStats {
	s.mu.Lock()
	defer s.mu.Unlock()
	return SinkStats{Slots: s.cfg.Slots, BaseMs: float64(s.cfg.Base.Microseconds()) / 1000, Busy: s.busy,
		Waiting: len(s.waiting), Paused: s.paused, Writes: s.writes, OutOfOrder: s.outOfOrder, Aborted: s.aborted}
}
