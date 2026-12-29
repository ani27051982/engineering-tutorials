// Package dcache is a teaching implementation of a distributed cache.
//
// A cluster of cache nodes (node.go), each an HTTP server with an LRU + TTL
// store (store.go), is used through a client (client.go) that:
//
//   - shards keys over the nodes with consistent hashing (ring.go);
//   - writes every key to 2 nodes (replication factor 2) and reads from the
//     next replica when a node is down (failover);
//   - keeps the hottest keys in a small near cache inside the client
//     (nearcache.go), revalidated by version like an HTTP ETag;
//
// and CacheAside (cacheaside.go) puts the client in front of a slow fake
// database (SlowDB, in the same file), counting hits and misses.
//
// Time comes from an injected Clock and versions from an injected counter,
// so every test and golden file is exactly repeatable.
//
// Author: Animesh Kumar Dubey
package dcache

import (
	"sync"
	"sync/atomic"
	"time"
)

// Clock is the source of time. Injecting it lets tests expire a TTL by
// advancing a fake clock instead of sleeping.
type Clock interface {
	Now() time.Time
}

// SystemClock is the real wall clock.
type SystemClock struct{}

// Now implements Clock.
func (SystemClock) Now() time.Time { return time.Now() }

// FakeClock is a manually advanced clock for tests and examples.
// It is safe for concurrent use.
type FakeClock struct {
	mu sync.Mutex
	t  time.Time
}

// NewFakeClock returns a clock frozen at start.
func NewFakeClock(start time.Time) *FakeClock { return &FakeClock{t: start} }

// Now implements Clock.
func (f *FakeClock) Now() time.Time {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.t
}

// Advance moves the clock forward (or backward, for negative d).
func (f *FakeClock) Advance(d time.Duration) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.t = f.t.Add(d)
}

// Counter is a version source: every call to Next returns a larger number.
//
// Versions order the writes to one key. Every client of one cluster must
// draw from sources that only go up across clients, or a slow client's
// write could be ordered before an older one. Tests share one Counter; a
// real deployment would use a hybrid logical clock or a version issued by
// the database row being cached.
//
// The same holds across a restart: a Counter that starts at 0 again issues
// versions the nodes have already seen, and they drop those writes as
// stale without an error. Start it at time.Now().UnixNano().
type Counter struct{ n atomic.Uint64 }

// NewCounter returns a counter whose first Next is start+1.
func NewCounter(start uint64) *Counter {
	c := &Counter{}
	c.n.Store(start)
	return c
}

// Next returns the next version.
func (c *Counter) Next() uint64 { return c.n.Add(1) }
