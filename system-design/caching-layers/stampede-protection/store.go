// The shared cache (think Redis or memcached) that every app instance
// reads and fills. Entries carry two expiry times: FreshUntil (the soft
// TTL, after which a value must be recomputed) and StaleUntil (the hard
// TTL, until which stale-while-revalidate may still serve it). Writes are
// checked against a fencing token and a version floor per key, so a slow
// or paused recompute can never put an older value back over a newer one.
//
// Author: Animesh Kumar Dubey

package stampede

import (
	"fmt"
	"sort"
	"sync"
	"time"
)

// Entry is one cached value.
type Entry struct {
	Value      string        `json:"value"`
	Version    int64         `json:"version"`
	Token      uint64        `json:"token,omitempty"` // fencing token of the lease that wrote it (0: no lease)
	WrittenAt  time.Time     `json:"-"`
	FreshUntil time.Time     `json:"-"`
	StaleUntil time.Time     `json:"-"`
	Delta      time.Duration `json:"-"` // how long the recompute that produced it took (XFetch)
}

// Fresh reports whether the entry is within its soft TTL at now.
func (e Entry) Fresh(now time.Time) bool { return now.Before(e.FreshUntil) }

// sameWrite reports whether e and o come from the same write to the store.
func (e Entry) sameWrite(o Entry) bool {
	return e.Token == o.Token && e.Version == o.Version && e.WrittenAt.Equal(o.WrittenAt)
}

// WriteResult says what Put did.
type WriteResult string

// Write results.
const (
	Stored       WriteResult = "stored"
	Fenced       WriteResult = "fenced"        // token lower than one already used for the key
	OlderVersion WriteResult = "older_version" // version older than one already seen for the key
)

// Store is a sharded in-memory cache shared by every app instance. It is
// safe for concurrent use.
type Store struct {
	mu     sync.RWMutex // guards ring and shards
	ring   *Ring
	shards map[string]*shard

	metaMu sync.Mutex
	fence  map[string]uint64 // highest fencing token accepted or issued by an invalidation, per key
	floor  map[string]int64  // highest version written or invalidated, per key

	// CheckFence and CheckVersion turn the two write guards on (NewStore
	// sets both). Tests turn them off to show the anomaly they prevent.
	CheckFence   bool
	CheckVersion bool
}

type shard struct {
	mu      sync.Mutex
	entries map[string]Entry
	reads   uint64
	writes  uint64
}

// ShardNames returns n shard names: shard-0, shard-1, ...
func ShardNames(n int) []string {
	out := make([]string, n)
	for i := range out {
		out[i] = fmt.Sprintf("shard-%d", i)
	}
	return out
}

// NewStore builds a store with n shards on a ring of 64 virtual nodes each.
func NewStore(n int) *Store {
	if n < 1 {
		n = 1
	}
	s := &Store{ring: NewRing(64), shards: map[string]*shard{}, fence: map[string]uint64{}, floor: map[string]int64{},
		CheckFence: true, CheckVersion: true}
	for _, name := range ShardNames(n) {
		s.ring.Add(name)
		s.shards[name] = &shard{entries: map[string]Entry{}}
	}
	return s
}

func (s *Store) shardFor(key string) (string, *shard) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	name := s.ring.Owner(key)
	return name, s.shards[name]
}

// Get returns the entry for key if it is still within its hard TTL. An
// entry past StaleUntil is deleted (lazy expiry, as Redis does on access).
func (s *Store) Get(key string, now time.Time) (Entry, bool) {
	_, sh := s.shardFor(key)
	sh.mu.Lock()
	defer sh.mu.Unlock()
	sh.reads++
	e, ok := sh.entries[key]
	if !ok {
		return Entry{}, false
	}
	if !now.Before(e.StaleUntil) {
		delete(sh.entries, key)
		return Entry{}, false
	}
	return e, true
}

// Peek returns the entry without counting a read or expiring it.
func (s *Store) Peek(key string) (Entry, bool) {
	_, sh := s.shardFor(key)
	sh.mu.Lock()
	defer sh.mu.Unlock()
	e, ok := sh.entries[key]
	return e, ok
}

// Put writes e for key unless a guard rejects it:
//
//   - fence: e.Token > 0 and lower than a token already seen for key (a
//     lease holder whose lease expired and was given to someone else, or
//     a recompute that started before an invalidation);
//   - version: e.Version lower than the highest version seen for key (a
//     recompute that read the database before a newer write landed).
//
// A write with Token 0 (no lease) skips the fence check but not the
// version check.
func (s *Store) Put(key string, e Entry) WriteResult {
	s.metaMu.Lock()
	defer s.metaMu.Unlock()
	if s.CheckFence && e.Token > 0 && e.Token < s.fence[key] {
		return Fenced
	}
	if s.CheckVersion && e.Version < s.floor[key] {
		return OlderVersion
	}
	if e.Token > s.fence[key] {
		s.fence[key] = e.Token
	}
	if e.Version > s.floor[key] {
		s.floor[key] = e.Version
	}
	if e.StaleUntil.Before(e.FreshUntil) {
		e.StaleUntil = e.FreshUntil
	}
	_, sh := s.shardFor(key)
	sh.mu.Lock()
	sh.entries[key] = e
	sh.writes++
	sh.mu.Unlock()
	return Stored
}

// Invalidate deletes key after the database row changed to version, and
// raises the key's fence to token (from LeaseService.Invalidate, or 0), so
// that a recompute that read the old row cannot write it back.
func (s *Store) Invalidate(key string, version int64, token uint64) {
	s.metaMu.Lock()
	defer s.metaMu.Unlock()
	if version > s.floor[key] {
		s.floor[key] = version
	}
	if token > s.fence[key] {
		s.fence[key] = token
	}
	_, sh := s.shardFor(key)
	sh.mu.Lock()
	delete(sh.entries, key)
	sh.writes++
	sh.mu.Unlock()
}

// Expire ends the soft TTL of key now (the value stays servable as stale
// until its hard TTL). It returns false if the key is not cached.
func (s *Store) Expire(key string, now time.Time) bool {
	_, sh := s.shardFor(key)
	sh.mu.Lock()
	defer sh.mu.Unlock()
	e, ok := sh.entries[key]
	if !ok {
		return false
	}
	e.FreshUntil = now
	if !e.StaleUntil.After(now) {
		delete(sh.entries, key)
		return true
	}
	sh.entries[key] = e
	return true
}

// Flush deletes every entry (a restart of the cache, or FLUSHALL). Fences
// and version floors are kept: they protect correctness, not speed.
func (s *Store) Flush() int {
	s.mu.RLock()
	defer s.mu.RUnlock()
	n := 0
	for _, sh := range s.shards {
		sh.mu.Lock()
		n += len(sh.entries)
		sh.entries = map[string]Entry{}
		sh.mu.Unlock()
	}
	return n
}

// Len returns the number of entries (expired ones not yet removed included).
func (s *Store) Len() int {
	s.mu.RLock()
	defer s.mu.RUnlock()
	n := 0
	for _, sh := range s.shards {
		sh.mu.Lock()
		n += len(sh.entries)
		sh.mu.Unlock()
	}
	return n
}

// ShardStat is one shard's size and traffic.
type ShardStat struct {
	Name    string `json:"name"`
	Entries int    `json:"entries"`
	Reads   uint64 `json:"reads"`
	Writes  uint64 `json:"writes"`
}

// Shards returns per-shard statistics sorted by name.
func (s *Store) Shards() []ShardStat {
	s.mu.RLock()
	defer s.mu.RUnlock()
	out := make([]ShardStat, 0, len(s.shards))
	for name, sh := range s.shards {
		sh.mu.Lock()
		out = append(out, ShardStat{Name: name, Entries: len(sh.entries), Reads: sh.reads, Writes: sh.writes})
		sh.mu.Unlock()
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Name < out[j].Name })
	return out
}

// AddShard puts a new, empty shard on the ring. Keys the ring now assigns
// to it are dropped from their old shards (memcached-style: nobody copies
// them), so they miss on the next read. It returns how many cached keys
// moved.
func (s *Store) AddShard(name string) int {
	s.mu.Lock()
	defer s.mu.Unlock()
	if _, ok := s.shards[name]; ok {
		return 0
	}
	s.ring.Add(name)
	s.shards[name] = &shard{entries: map[string]Entry{}}
	moved := 0
	for old, sh := range s.shards {
		if old == name {
			continue
		}
		sh.mu.Lock()
		for k := range sh.entries {
			if s.ring.Owner(k) != old {
				delete(sh.entries, k)
				moved++
			}
		}
		sh.mu.Unlock()
	}
	return moved
}

// RemoveShard takes a shard off the ring (it failed or was retired); its
// entries are lost and its keys go to the next shard on the ring.
func (s *Store) RemoveShard(name string) int {
	s.mu.Lock()
	defer s.mu.Unlock()
	sh, ok := s.shards[name]
	if !ok {
		return 0
	}
	s.ring.Remove(name)
	delete(s.shards, name)
	sh.mu.Lock()
	defer sh.mu.Unlock()
	return len(sh.entries)
}

// Owner returns the shard that owns key.
func (s *Store) Owner(key string) string {
	name, _ := s.shardFor(key)
	return name
}
