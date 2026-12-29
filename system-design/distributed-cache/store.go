// In-memory store of one cache node: an entry-count LRU with per-entry TTLs,
// lazy expiry, versioned writes and delete tombstones.
//
// Author: Animesh Kumar Dubey

package dcache

import (
	"errors"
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

// ErrBadTTL is returned for a negative TTL. Taking it as "no expiry" would
// keep for ever what the caller computed to be over already.
var ErrBadTTL = errors.New("dcache: negative TTL")

// StoreStats counts what a store did.
type StoreStats struct {
	Hits        int `json:"hits"`
	Misses      int `json:"misses"`
	Evictions   int `json:"evictions"`
	Expirations int `json:"expirations"`
	StaleWrites int `json:"stale_writes"`
	Keys        int `json:"keys"`

	// Rejected counts writes refused as too large or out of memory.
	Rejected int `json:"rejected,omitempty"`

	// The fields below are only set by a memory-bounded store
	// (NewMemoryStore); omitempty keeps the entry-count store's JSON as
	// it always was.

	// MaxBytes is the configured memory limit.
	MaxBytes int64 `json:"max_bytes,omitempty"`
	// ItemBytes is what the stored items need (keys, values, headers).
	ItemBytes int64 `json:"item_bytes,omitempty"`
	// ChunkBytes is what they actually occupy after rounding up to their
	// class's chunk size; ChunkBytes - ItemBytes is internal fragmentation.
	ChunkBytes int64 `json:"chunk_bytes,omitempty"`
	// PagesAssigned is how many pages size classes have taken.
	PagesAssigned int64 `json:"pages_assigned,omitempty"`
	// PageMoves counts pages reassigned between classes (Automove).
	PageMoves int `json:"page_moves,omitempty"`
}

// entryTable is where a Store keeps its entries: an entry-count LRU
// (NewStore) or memcached-style slab classes bounded by bytes
// (NewMemoryStore).
type entryTable interface {
	get(key string) (Entry, bool)
	peek(key string) (Entry, bool)
	// put stores e and returns how many other entries it evicted.
	put(key string, e Entry) (int, error)
	remove(key string) bool
	len() int
	keys() []string
	reset()
}

// countTable adapts the plain LRU to entryTable.
type countTable struct{ *lru[Entry] }

func (c countTable) put(key string, e Entry) (int, error) { return c.lru.put(key, e), nil }
func (c countTable) reset()                               { *c.lru = *newLRU[Entry](c.capacity) }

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
	data  entryTable
	stats StoreStats
}

// NewStore creates a store holding at most capacity entries (tombstones
// included). Values below 1 become 1.
func NewStore(capacity int, clock Clock) *Store {
	if clock == nil {
		clock = SystemClock{}
	}
	return &Store{clock: clock, data: countTable{newLRU[Entry](capacity)}}
}

// NewMemoryStore creates a store bounded by bytes with memcached-style slab
// classes (see MemoryConfig). Use it when values vary in size: an entry
// count says nothing about memory once one value is 100 bytes and another
// 500 KB.
func NewMemoryStore(cfg MemoryConfig, clock Clock) *Store {
	if clock == nil {
		clock = SystemClock{}
	}
	return &Store{clock: clock, data: newSlabTable(cfg)}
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
	return s.write(key, Entry{Value: value, Version: version}, ttl) == nil
}

// Put is Set with the reason for a refusal: ErrStaleVersion, ErrBadTTL,
// ErrTooLarge or ErrOutOfMemory (the last two only from a memory-bounded
// store). After one of the last two the key holds nothing: see putLocked.
func (s *Store) Put(key, value string, version uint64, ttl time.Duration) error {
	return s.write(key, Entry{Value: value, Version: version}, ttl)
}

// Delete replaces key with a tombstone at version, kept for tombstoneTTL
// (it should outlive the longest delay a replica write can have). It
// returns false for a stale delete.
func (s *Store) Delete(key string, version uint64, tombstoneTTL time.Duration) bool {
	return s.write(key, Entry{Version: version, Deleted: true}, tombstoneTTL) == nil
}

// Apply stores an entry exactly as given (value or tombstone, with its
// absolute expiry), subject to the same version check. Replication and
// rebalancing use it to copy entries between nodes without resetting
// their TTLs. An entry whose life is over is not stored, but it still
// replaces an older copy: that one must not be served any longer.
func (s *Store) Apply(key string, e Entry) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.expired(e) {
		if old, ok := s.lookup(key, false); ok && old.Version <= e.Version {
			s.data.remove(key)
		}
		return nil
	}
	return s.putLocked(key, e)
}

func (s *Store) write(key string, e Entry, ttl time.Duration) error {
	if ttl < 0 {
		return ErrBadTTL
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if ttl > 0 {
		e.ExpiresAt = s.clock.Now().Add(ttl)
	}
	return s.putLocked(key, e)
}

// putLocked stores e if the key holds nothing newer. A refused item (too
// large, no memory for its size) takes the older copy with it, so a stale
// value is not served; a tombstone at the refused version stays in its
// place, so that an even older write arriving late is not served either.
func (s *Store) putLocked(key string, e Entry) error {
	old, had := s.lookup(key, false)
	if had && old.Version > e.Version {
		s.stats.StaleWrites++
		return ErrStaleVersion
	}
	n, err := s.data.put(key, e)
	s.stats.Evictions += n
	if had && !e.Deleted && IsRefusal(err) {
		s.buryLocked(key, e.Version)
	}
	return err
}

func (s *Store) buryLocked(key string, version uint64) {
	n, _ := s.data.put(key, Entry{Version: version, Deleted: true, ExpiresAt: s.clock.Now().Add(DefaultTombstoneTTL)})
	s.stats.Evictions += n
}

// refuse turns a write away before it is stored, with the same effect on
// the older copy as a refusal by the table. It returns reason, or
// ErrStaleVersion if the key holds something newer.
func (s *Store) refuse(key string, version uint64, reason error) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	old, had := s.lookup(key, false)
	if had && old.Version > version {
		s.stats.StaleWrites++
		return ErrStaleVersion
	}
	if had {
		s.buryLocked(key, version)
	}
	s.stats.Rejected++
	return reason
}

// keepOnly drops every key that keep does not want.
func (s *Store) keepOnly(keep func(key string) bool) {
	// Ask keep without the lock, so reads go on while it works through
	// a large store.
	var drop []string
	for _, k := range s.Keys() {
		if !keep(k) {
			drop = append(drop, k)
		}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	for _, k := range drop {
		s.data.remove(k)
	}
}

// Snapshot returns the live entries (tombstones included), most recently
// used first, at most limit of them (0 = all). Rebalancing streams a
// snapshot to a joining node, hottest keys first.
func (s *Store) Snapshot(limit int) []KeyEntry {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := []KeyEntry{}
	for _, k := range s.data.keys() {
		if limit > 0 && len(out) >= limit {
			break
		}
		if e, ok := s.data.peek(k); ok && !s.expired(e) {
			out = append(out, KeyEntry{Key: k, Entry: e})
		}
	}
	return out
}

// KeyEntry is one entry with its key, as Snapshot returns it.
type KeyEntry struct {
	Key   string
	Entry Entry
}

// SlabClasses describes the size classes that hold pages (nil for an
// entry-count store).
func (s *Store) SlabClasses() []SlabClassStats {
	s.mu.Lock()
	defer s.mu.Unlock()
	if t, ok := s.data.(*slabTable); ok {
		return t.classStats()
	}
	return nil
}

// IsRefusal reports whether err is a store refusing an item (too large or
// out of memory) rather than a node failure.
func IsRefusal(err error) bool {
	return errors.Is(err, ErrTooLarge) || errors.Is(err, ErrOutOfMemory)
}

// Wipe empties the store, as a process restart would.
func (s *Store) Wipe() {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.data.reset()
}

// Stats returns a snapshot of the counters.
func (s *Store) Stats() StoreStats {
	s.mu.Lock()
	defer s.mu.Unlock()
	st := s.stats
	st.Keys = s.data.len()
	if t, ok := s.data.(*slabTable); ok {
		t.memStats(&st)
	}
	return st
}

// Keys returns the stored keys (tombstones included), most recently used
// first. Meant for tests and the lesson's examples.
func (s *Store) Keys() []string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.data.keys()
}
