// In-memory store of one cache node: an entry-count LRU with per-entry TTLs,
// lazy expiry, versioned writes and delete tombstones.
//
// Author: Animesh Kumar Dubey

package dcache

import (
	"sync"
	"time"
)

// Entry is one cached value as a node stores it.
type Entry struct {
	// Value is the cached bytes (a string keeps the lesson readable).
	Value string
	// Version orders writes to the same key: a write with a lower version
	// than the stored one is stale and ignored.
	Version uint64
	// ExpiresAt is when the entry stops being served; zero means never.
	ExpiresAt time.Time
	// Deleted marks a tombstone: the key was deleted at Version. The
	// tombstone is kept (until it expires) so that an older write arriving
	// late, for example a delayed replica write, cannot bring the value
	// back to life.
	Deleted bool
}

// StoreStats counts what a store did.
type StoreStats struct {
	Hits        int `json:"hits"`
	Misses      int `json:"misses"`
	Evictions   int `json:"evictions"`
	Expirations int `json:"expirations"`
	StaleWrites int `json:"stale_writes"`
	Keys        int `json:"keys"`
}

// Store is the in-memory store of one cache node: an LRU bounded by entry
// count, with a TTL per entry and versioned writes.
//
// Expiry is lazy: an expired entry is removed when it is next read (or
// pushed out by the LRU). That costs nothing per tick, unlike a sweeper
// goroutine, at the price of holding dead entries until they are touched;
// Redis combines this with sampling a few keys per second.
//
// Store is safe for concurrent use.
type Store struct {
	mu    sync.Mutex
	clock Clock
	data  *lru[Entry]
	stats StoreStats
}

// NewStore creates a store holding at most capacity entries (tombstones
// included). Values below 1 become 1.
func NewStore(capacity int, clock Clock) *Store {
	if clock == nil {
		clock = SystemClock{}
	}
	return &Store{clock: clock, data: newLRU[Entry](capacity)}
}

func (s *Store) expired(e Entry) bool {
	// At exactly ExpiresAt the entry is already gone: a TTL of 10 s set at
	// t=0 serves reads in [0, 10 s) and not at 10 s.
	return !e.ExpiresAt.IsZero() && !s.clock.Now().Before(e.ExpiresAt)
}

// lookup returns the live entry for key, dropping it if expired. Callers
// hold the lock.
func (s *Store) lookup(key string, touch bool) (Entry, bool) {
	var e Entry
	var ok bool
	if touch {
		e, ok = s.data.get(key)
	} else {
		e, ok = s.data.peek(key)
	}
	if ok && s.expired(e) {
		s.data.remove(key)
		s.stats.Expirations++
		return Entry{}, false
	}
	return e, ok
}

// Get returns the value of key. Absent, expired and deleted keys are misses.
func (s *Store) Get(key string) (Entry, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	e, ok := s.lookup(key, true)
	if !ok || e.Deleted {
		s.stats.Misses++
		return Entry{}, false
	}
	s.stats.Hits++
	return e, true
}

// Set stores value at version for ttl (0 = no expiry). It returns false,
// changing nothing, when the key already holds a higher version (a stale
// write). An equal version is accepted again, so a retried write is
// harmless.
func (s *Store) Set(key, value string, version uint64, ttl time.Duration) bool {
	return s.write(key, Entry{Value: value, Version: version}, ttl)
}

// Delete replaces key with a tombstone at version, kept for tombstoneTTL
// (it should outlive the longest delay a replica write can have). It
// returns false for a stale delete.
func (s *Store) Delete(key string, version uint64, tombstoneTTL time.Duration) bool {
	return s.write(key, Entry{Version: version, Deleted: true}, tombstoneTTL)
}

func (s *Store) write(key string, e Entry, ttl time.Duration) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if old, ok := s.lookup(key, false); ok && old.Version > e.Version {
		s.stats.StaleWrites++
		return false
	}
	if ttl > 0 {
		e.ExpiresAt = s.clock.Now().Add(ttl)
	}
	s.stats.Evictions += s.data.put(key, e)
	return true
}

// Wipe empties the store, as a process restart would.
func (s *Store) Wipe() {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.data = newLRU[Entry](s.data.capacity)
}

// Stats returns a snapshot of the counters.
func (s *Store) Stats() StoreStats {
	s.mu.Lock()
	defer s.mu.Unlock()
	st := s.stats
	st.Keys = s.data.len()
	return st
}

// Keys returns the stored keys (tombstones included), most recently used
// first. Meant for tests and the lesson's examples.
func (s *Store) Keys() []string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.data.keys()
}
