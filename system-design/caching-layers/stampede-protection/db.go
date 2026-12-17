// A fake database for the HTTP service and the tests: every read takes a
// fixed latency (the expensive recompute), every row has a version that a
// write bumps, and tests can hold all reads at a gate to line up a
// stampede deterministically. It counts queries, the queries in flight and
// the peak, which is what a stampede shows up as.
//
// Author: Animesh Kumar Dubey

package stampede

import (
	"context"
	"errors"
	"fmt"
	"sync"
	"time"
)

// ErrDBDown is returned by reads while the database is set to fail.
var ErrDBDown = errors.New("database unavailable")

// DB is the fake source of truth. It is safe for concurrent use.
type DB struct {
	mu       sync.Mutex
	versions map[string]int64
	latency  time.Duration
	failing  bool
	gate     chan struct{}
	queries  uint64
	inflight int
	peak     int
	waiting  chan struct{} // signalled whenever inflight changes (tests)
}

// NewDB creates a database whose reads take latency.
func NewDB(latency time.Duration) *DB {
	return &DB{versions: map[string]int64{}, latency: latency, waiting: make(chan struct{}, 1)}
}

// Read returns the value and version key had when the read started,
// after the read latency (or once the gate opens).
func (d *DB) Read(ctx context.Context, key string) (string, int64, error) {
	d.mu.Lock()
	d.queries++
	d.inflight++
	if d.inflight > d.peak {
		d.peak = d.inflight
	}
	gate, latency := d.gate, d.latency
	// The query reads a snapshot taken when it starts, like a database
	// transaction: a write that lands while the query runs is not seen.
	v := d.versions[key]
	if v == 0 {
		v = 1
	}
	d.mu.Unlock()
	d.signal()
	defer func() {
		d.mu.Lock()
		d.inflight--
		d.mu.Unlock()
		d.signal()
	}()
	if gate != nil {
		select {
		case <-gate:
		case <-ctx.Done():
			return "", 0, ctx.Err()
		}
	} else if latency > 0 {
		t := time.NewTimer(latency)
		defer t.Stop()
		select {
		case <-t.C:
		case <-ctx.Done():
			return "", 0, ctx.Err()
		}
	}
	d.mu.Lock()
	defer d.mu.Unlock()
	if d.failing {
		return "", 0, ErrDBDown
	}
	return fmt.Sprintf("value of %s (v%d)", key, v), v, nil
}

func (d *DB) signal() {
	select {
	case d.waiting <- struct{}{}:
	default:
	}
}

// Write changes key in the database and returns its new version.
func (d *DB) Write(key string) int64 {
	d.mu.Lock()
	defer d.mu.Unlock()
	if d.versions[key] == 0 {
		d.versions[key] = 1
	}
	d.versions[key]++
	return d.versions[key]
}

// SetLatency changes the read latency.
func (d *DB) SetLatency(l time.Duration) {
	d.mu.Lock()
	d.latency = l
	d.mu.Unlock()
}

// SetFailing makes reads fail (true) or succeed (false).
func (d *DB) SetFailing(f bool) {
	d.mu.Lock()
	d.failing = f
	d.mu.Unlock()
}

// Hold makes every read wait until the returned function is called.
func (d *DB) Hold() (release func()) {
	g := make(chan struct{})
	d.mu.Lock()
	d.gate = g
	d.mu.Unlock()
	var once sync.Once
	return func() {
		once.Do(func() {
			d.mu.Lock()
			if d.gate == g {
				d.gate = nil
			}
			d.mu.Unlock()
			close(g)
		})
	}
}

// WaitInflight blocks until exactly n reads are in flight or ctx ends.
func (d *DB) WaitInflight(ctx context.Context, n int) error {
	for {
		if d.Inflight() == n {
			return nil
		}
		select {
		case <-d.waiting:
		case <-ctx.Done():
			return fmt.Errorf("waiting for %d reads in flight (have %d): %w", n, d.Inflight(), ctx.Err())
		case <-time.After(5 * time.Millisecond):
		}
	}
}

// Queries returns the number of reads so far.
func (d *DB) Queries() uint64 {
	d.mu.Lock()
	defer d.mu.Unlock()
	return d.queries
}

// Inflight returns the number of reads in progress.
func (d *DB) Inflight() int {
	d.mu.Lock()
	defer d.mu.Unlock()
	return d.inflight
}

// Peak returns the largest number of reads in flight at once.
func (d *DB) Peak() int {
	d.mu.Lock()
	defer d.mu.Unlock()
	return d.peak
}
