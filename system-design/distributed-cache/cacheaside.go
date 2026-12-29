// Fake slow versioned database and a cache-aside wrapper that loads on misses,
// deletes on writes and rejects stale fills by version.
//
// Author: Animesh Kumar Dubey

package dcache

import (
	"errors"
	"fmt"
	"sync"
	"time"
)

// ErrNotFound is returned by SlowDB and CacheAside for a key that does not
// exist in the database.
var ErrNotFound = errors.New("dcache: not found")

// ErrNotInvalidated is returned by CacheAside.Update when the row was
// written but the cache could not be told. The update itself succeeded: do
// not repeat or undo it. A cached older value can be served until its TTL.
var ErrNotInvalidated = errors.New("dcache: row saved, but the cached copy was not invalidated")

// SlowDB is a fake database whose every call costs Latency. The cost is
// paid through an injected Sleep function: tests pass a FakeClock's
// Advance (so time "passes" instantly and TTLs still see it), the demo
// passes time.Sleep. It counts reads and writes so the lesson can show how
// many database calls the cache saved.
//
// Every row carries a version that goes up on each write, like a row
// version column or MVCC timestamp. CacheAside stamps cache entries with
// it, which is what lets the cache reject a fill carrying an old row.
type SlowDB struct {
	mu      sync.Mutex
	data    map[string]row
	latency time.Duration
	sleep   func(time.Duration)
	reads   int
	writes  int
}

type row struct {
	value   string
	version uint64
}

// NewSlowDB creates a database with the given contents (copied, each row
// at version 1), per-call latency and sleep function (nil means no waiting
// at all).
func NewSlowDB(data map[string]string, latency time.Duration, sleep func(time.Duration)) *SlowDB {
	if sleep == nil {
		sleep = func(time.Duration) {}
	}
	db := &SlowDB{data: map[string]row{}, latency: latency, sleep: sleep}
	for k, v := range data {
		db.data[k] = row{v, 1}
	}
	return db
}

// Get reads key and its row version, paying the latency.
func (db *SlowDB) Get(key string) (string, uint64, error) {
	db.sleep(db.latency)
	db.mu.Lock()
	defer db.mu.Unlock()
	db.reads++
	r, ok := db.data[key]
	if !ok {
		return "", 0, ErrNotFound
	}
	return r.value, r.version, nil
}

// Put writes key, paying the latency, and returns the new row version.
func (db *SlowDB) Put(key, value string) uint64 {
	db.sleep(db.latency)
	db.mu.Lock()
	defer db.mu.Unlock()
	db.writes++
	r := row{value, db.data[key].version + 1}
	db.data[key] = r
	return r.version
}

// Reads returns the number of Get calls so far.
func (db *SlowDB) Reads() int {
	db.mu.Lock()
	defer db.mu.Unlock()
	return db.reads
}

// Writes returns the number of Put calls so far.
func (db *SlowDB) Writes() int {
	db.mu.Lock()
	defer db.mu.Unlock()
	return db.writes
}

// AsideStats counts what CacheAside did.
type AsideStats struct {
	Reads  int `json:"reads"`
	Hits   int `json:"hits"`
	Misses int `json:"misses"`
	// CacheErrors counts reads where the cache cluster could not be asked
	// and the database answered instead.
	CacheErrors int `json:"cache_errors"`
	// HitPermille is Hits / Reads in thousandths.
	HitPermille int `json:"hit_permille"`
}

// CacheAside is the cache-aside (lazy loading) pattern: the application
// reads the cache first, and on a miss reads the database and fills the
// cache. Writes go to the database, then delete the cached copy.
//
// Deleting on write, rather than writing the new value into the cache,
// avoids a race where two writers update the database in one order and
// the cache in the other, leaving the cache wrong until the TTL expires;
// the next read simply reloads. The TTL is the safety net for every other
// way the cache and the database can disagree.
//
// One race remains in textbook cache-aside: a reader loads row version 1,
// a writer commits version 2 and deletes the cache entry, and only then
// does the slow reader fill the cache with version 1, which stays until
// its TTL. Here every fill and delete carries the database row version, so
// the delete leaves a version-2 tombstone and the late version-1 fill is
// rejected as stale.
//
// The cache is an optimisation, never a dependency: if the cluster cannot
// be reached, reads fall through to the database. An update during such an
// outage saves the row but cannot invalidate (ErrNotInvalidated).
type CacheAside struct {
	cache Cache
	db    *SlowDB
	ttl   time.Duration

	mu    sync.Mutex
	stats AsideStats
}

// NewCacheAside puts cache in front of db, caching loaded values for ttl.
// cache is a *Client (client-side replication) or a *ClusterClient
// (server-side replication with a coordinator).
func NewCacheAside(cache Cache, db *SlowDB, ttl time.Duration) *CacheAside {
	return &CacheAside{cache: cache, db: db, ttl: ttl}
}

// Get returns the value of key from the cache or, on a miss, the database.
func (a *CacheAside) Get(key string) (string, error) {
	v, ok, err := a.cache.Get(key)
	a.mu.Lock()
	a.stats.Reads++
	switch {
	case err != nil:
		a.stats.CacheErrors++
		a.stats.Misses++
	case ok:
		a.stats.Hits++
	default:
		a.stats.Misses++
	}
	a.mu.Unlock()
	if err == nil && ok {
		return v, nil
	}
	v, version, dbErr := a.db.Get(key)
	if dbErr != nil {
		return "", dbErr
	}
	if err == nil {
		a.fill(key, v, version)
	}
	return v, nil
}

// fill stores a loaded row in the cache. It is a separate step so tests
// can interleave it with a concurrent update. A failed fill is harmless
// (the next read misses again), so its error is ignored.
func (a *CacheAside) fill(key, value string, version uint64) {
	_ = a.cache.SetAt(key, value, version, a.ttl)
}

// Update writes key to the database and invalidates the cached copy with
// a tombstone at the new row version. Its only error is ErrNotInvalidated.
func (a *CacheAside) Update(key, value string) error {
	version := a.db.Put(key, value)
	if err := a.cache.DeleteAt(key, version); err != nil {
		return fmt.Errorf("%w: %w", ErrNotInvalidated, err)
	}
	return nil
}

// Stats returns a snapshot of the counters.
func (a *CacheAside) Stats() AsideStats {
	a.mu.Lock()
	defer a.mu.Unlock()
	s := a.stats
	if s.Reads > 0 {
		s.HitPermille = s.Hits * 1000 / s.Reads
	}
	return s
}
