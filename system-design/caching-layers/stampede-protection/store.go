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

	seq uint64 // the store's number for this write (0: never stored)
}

// Fresh reports whether the entry is within its soft TTL at now.
func (e Entry) Fresh(now time.Time) bool { return now.Before(e.FreshUntil) }

// sameWrite reports whether e and o come from the same write to the store.
func (e Entry) sameWrite(o Entry) bool { return e.seq == o.seq }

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
	guards map[string]*guard
	seq    uint64

	// CheckFence and CheckVersion turn the two write guards on (NewStore
	// sets both). Tests turn them off to show the anomaly they prevent.
	CheckFence   bool
	CheckVersion bool
}

// guard is what the store remembers about a key to refuse old writes. It
// outlives the entry (an invalidation deletes the entry, not the guard)
// until Sweep finds it unused for long enough.
type guard struct {
	fence uint64    // highest fencing token accepted or issued by an invalidation
	floor int64     // highest version written or invalidated
	gone  int64     // version of the last invalidation (0: none)
	idle  time.Time // when Sweep first saw it without a new write (zero: written since)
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
	s := &Store{ring: NewRing(64), shards: map[string]*shard{}, guards: map[string]*guard{},
		CheckFence: true, CheckVersion: true}
	for _, name := range ShardNames(n) {
		s.ring.Add(name)
		s.shards[name] = &shard{entries: map[string]Entry{}}
	}
	return s
}

// onShard runs f on the shard that owns key, with that shard locked. The
// ring stays locked for reading meanwhile: if AddShard could move the key
// between the choice of the shard and the write, the entry would end up on
// a shard that no longer owns it, where no invalidation finds it.
func (s *Store) onShard(key string, f func(sh *shard)) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	sh := s.shards[s.ring.Owner(key)]
	sh.mu.Lock()
	defer sh.mu.Unlock()
	f(sh)
}

// guardOf returns key's guard for a write (metaMu must be held).
func (s *Store) guardOf(key string) *guard {
	g := s.guards[key]
	if g == nil {
		g = &guard{}
		s.guards[key] = g
	}
	g.idle = time.Time{}
	return g
}

// Get returns the entry for key if it is still within its hard TTL. An
// entry past StaleUntil is deleted (lazy expiry, as Redis does on access;
// Sweep removes the ones nobody asks for again).
func (s *Store) Get(key string, now time.Time) (e Entry, ok bool) {
	s.onShard(key, func(sh *shard) {
		sh.reads++
		if e, ok = sh.entries[key]; ok && !now.Before(e.StaleUntil) {
			delete(sh.entries, key)
			e, ok = Entry{}, false
		}
	})
	return e, ok
}

// Peek returns the entry without counting a read or expiring it.
func (s *Store) Peek(key string) (e Entry, ok bool) {
	s.onShard(key, func(sh *shard) { e, ok = sh.entries[key] })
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
	res, _ := s.swap(key, e)
	return res
}

// swap is Put, and also returns the entry that was cached until now (the
// zero Entry if there was none).
func (s *Store) swap(key string, e Entry) (WriteResult, Entry) {
	s.metaMu.Lock()
	defer s.metaMu.Unlock()
	g := s.guardOf(key)
	res := Stored
	switch {
	case s.CheckFence && e.Token > 0 && e.Token < g.fence:
		res = Fenced
	case s.CheckVersion && e.Version < g.floor:
		res = OlderVersion
	default:
		g.fence, g.floor = max(g.fence, e.Token), max(g.floor, e.Version)
		s.seq++
		e.seq = s.seq
		if e.StaleUntil.Before(e.FreshUntil) {
			e.StaleUntil = e.FreshUntil
		}
	}
	var prev Entry
	s.onShard(key, func(sh *shard) {
		prev = sh.entries[key]
		if res == Stored {
			sh.entries[key] = e
			sh.writes++
		}
	})
	return res, prev
}

// Invalidate deletes key after the database row changed to version, and
// raises the key's fence to token (from LeaseService.Invalidate, or 0), so
// that a recompute that read the old row cannot write it back.
func (s *Store) Invalidate(key string, version int64, token uint64) {
	s.metaMu.Lock()
	defer s.metaMu.Unlock()
	g := s.guardOf(key)
	g.fence, g.floor, g.gone = max(g.fence, token), max(g.floor, version), max(g.gone, version)
	s.onShard(key, func(sh *shard) {
		delete(sh.entries, key)
		sh.writes++
	})
}

// invalidated returns the version of key's last invalidation (0: none
// known). A recompute that started before it may carry the old row.
func (s *Store) invalidated(key string) int64 {
	s.metaMu.Lock()
	defer s.metaMu.Unlock()
	if g := s.guards[key]; g != nil {
		return g.gone
	}
	return 0
}

// Sweep removes what nobody asks for again, so that a stream of distinct
// keys cannot fill the memory: entries past their hard TTL, and the guards
// of keys that hold no entry and saw no write since a sweep at least keep
// ago. keep must be longer than any recompute can take, because without
// its guard a recompute that is still running could store an old value.
func (s *Store) Sweep(now time.Time, keep time.Duration) (entries, guards int) {
	s.metaMu.Lock()
	defer s.metaMu.Unlock()
	s.mu.RLock()
	defer s.mu.RUnlock()
	for _, sh := range s.shards {
		sh.mu.Lock()
		for k, e := range sh.entries {
			if !now.Before(e.StaleUntil) {
				delete(sh.entries, k)
				entries++
			}
		}
		sh.mu.Unlock()
	}
	for k, g := range s.guards {
		if g.idle.IsZero() {
			g.idle = now
			continue
		}
		if now.Sub(g.idle) < keep {
			continue
		}
		sh := s.shards[s.ring.Owner(k)]
		sh.mu.Lock()
		_, cached := sh.entries[k]
		sh.mu.Unlock()
		if !cached {
			delete(s.guards, k)
			guards++
		}
	}
	return entries, guards
}

// Expire ends the soft TTL of key now (the value stays servable as stale
// until its hard TTL). It returns false if the key is not cached.
func (s *Store) Expire(key string, now time.Time) (ok bool) {
	s.onShard(key, func(sh *shard) {
		var e Entry
		if e, ok = sh.entries[key]; !ok {
			return
		}
		e.FreshUntil = now
		if !e.StaleUntil.After(now) {
			delete(sh.entries, key)
			return
		}
		sh.entries[key] = e
	})
	return ok
}

// Flush deletes every entry (a restart of the cache, or FLUSHALL). Fences
// and version floors are kept (until Sweep finds them unused): they protect
// correctness, not speed.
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
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.ring.Owner(key)
}
