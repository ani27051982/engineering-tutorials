// Menu and restaurant-page cache for the dinner rush.
//
// Two levels. L2 is a shared cache (Redis-like) split into shards by key;
// it serves fresh entries for TTL, then serves the stale entry for StaleFor
// more while exactly one caller refreshes it (stale-while-revalidate), and
// when an entry is missing only one caller loads it from the database while
// the others wait for that load (request coalescing, also called single
// flight). L1 is a tiny near-cache inside each API node that keeps only hot
// keys (seen at least HotThreshold times in a window) for a short TTL.
//
// Why L1: a famous restaurant at 20:00 can take a few percent of every
// menu read in a city, and all of those reads land on the one L2 shard that
// owns its key. Copying hot keys into every node spreads that load over the
// fleet. The price is staleness up to NearTTL, which is fine for a menu
// page because the order path re-checks stock and price.
//
// The cache works on an injected time, so the simulation can drive it on a
// virtual clock (Lookup, then Complete when the simulated load finishes)
// and the HTTP service can use it synchronously (GetOrLoad).
//
// Author: Animesh Kumar Dubey

package delivery

import (
	"context"
	"fmt"
	"hash/fnv"
	"sync"
	"time"
)

// CacheOutcome says how a read was served.
type CacheOutcome string

// Cache outcomes.
const (
	NearHit   CacheOutcome = "near_hit"  // L1, no network hop
	Hit       CacheOutcome = "hit"       // L2 fresh
	StaleHit  CacheOutcome = "stale"     // L2 stale, served while one refresh runs
	Miss      CacheOutcome = "miss"      // loaded from the database by this caller
	Coalesced CacheOutcome = "coalesced" // waited for another caller's load
)

// CacheConfig tunes the cache. Zero TTL disables caching (every read is a
// miss), which is the "no cache" baseline.
type CacheConfig struct {
	TTL          time.Duration
	StaleFor     time.Duration
	Coalesce     bool
	Shards       int
	HotThreshold int
	HotWindow    time.Duration
	NearTTL      time.Duration
}

// DefaultCacheConfig is what the service runs with.
func DefaultCacheConfig() CacheConfig {
	return CacheConfig{TTL: 60 * time.Second, StaleFor: 30 * time.Second, Coalesce: true, Shards: 8,
		HotThreshold: 20, HotWindow: time.Second, NearTTL: 2 * time.Second}
}

type cacheEntry struct {
	val        []byte
	freshUntil time.Time
	staleUntil time.Time
}

// Flight is one in-progress load that others can wait for.
type Flight struct {
	done chan struct{}
	val  []byte
	err  error
	gen  int // invalidations of the key when the load began
}

// MenuCache is the shared L2 cache plus the local node's L1.
type MenuCache struct {
	mu        sync.Mutex
	cfg       CacheConfig
	entries   map[string]*cacheEntry
	flights   map[string]*Flight
	gens      map[string]int // key -> invalidations so far
	ShardHits []int
	Stats     map[CacheOutcome]int
	Loads     int
	local     *Node
}

// NewMenuCache creates a cache with its own local node (L1).
func NewMenuCache(cfg CacheConfig) *MenuCache {
	if cfg.Shards < 1 {
		cfg.Shards = 1
	}
	c := &MenuCache{cfg: cfg, entries: map[string]*cacheEntry{}, flights: map[string]*Flight{}, gens: map[string]int{},
		ShardHits: make([]int, cfg.Shards), Stats: map[CacheOutcome]int{}}
	c.local = c.NewNode()
	return c
}

// Config returns the configuration.
func (c *MenuCache) Config() CacheConfig { return c.cfg }

// ShardOf returns the L2 shard of a key.
func (c *MenuCache) ShardOf(key string) int {
	h := fnv.New32a()
	h.Write([]byte(key))
	return int(h.Sum32() % uint32(c.cfg.Shards))
}

// Lookup reads key from L2 at now. leader means the caller must load the
// value and call Complete (for a stale hit: refresh it in the background).
// For Coalesced the caller waits on the returned flight (or, in the
// simulation, until the leader's load finishes).
func (c *MenuCache) Lookup(key string, now time.Time) (val []byte, out CacheOutcome, fl *Flight, leader bool) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.ShardHits[c.ShardOf(key)]++
	e := c.entries[key]
	switch {
	case c.cfg.TTL > 0 && e != nil && now.Before(e.freshUntil):
		c.Stats[Hit]++
		return e.val, Hit, nil, false
	case c.cfg.TTL > 0 && e != nil && now.Before(e.staleUntil):
		c.Stats[StaleHit]++
		if _, busy := c.flights[key]; busy {
			return e.val, StaleHit, nil, false
		}
		fl = &Flight{done: make(chan struct{}), gen: c.gens[key]}
		c.flights[key] = fl
		c.Loads++
		return e.val, StaleHit, fl, true
	}
	if f, busy := c.flights[key]; busy && c.cfg.Coalesce {
		c.Stats[Coalesced]++
		return nil, Coalesced, f, false
	}
	c.Stats[Miss]++
	c.Loads++
	fl = &Flight{done: make(chan struct{}), gen: c.gens[key]}
	if c.cfg.Coalesce {
		c.flights[key] = fl
	}
	return nil, Miss, fl, true
}

// Complete stores a loaded value and wakes the waiters of fl. A load that
// began before the key was invalidated may have read the old menu: its waiters
// get it, but it is not stored. The result says whether the value may be kept
// in L1 too.
func (c *MenuCache) Complete(key string, val []byte, err error, now time.Time, fl *Flight) (current bool) {
	c.mu.Lock()
	current = err == nil && (fl == nil || fl.gen == c.gens[key])
	if current && c.cfg.TTL > 0 {
		c.entries[key] = &cacheEntry{val: val, freshUntil: now.Add(c.cfg.TTL), staleUntil: now.Add(c.cfg.TTL + c.cfg.StaleFor)}
	}
	if fl != nil {
		if c.flights[key] == fl {
			delete(c.flights, key)
		}
		fl.val, fl.err = val, err
		close(fl.done)
	}
	c.mu.Unlock()
	return current
}

// InFlight reports whether a load of key is running.
func (c *MenuCache) InFlight(key string) bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	_, ok := c.flights[key]
	return ok
}

// Invalidate drops key from L2 and the local L1 (other nodes' L1 copies
// expire within NearTTL). A load that is running now may have read the old
// value, so it is cut off: it will not be stored, and new readers start their
// own load instead of waiting for it.
func (c *MenuCache) Invalidate(key string) {
	c.mu.Lock()
	delete(c.entries, key)
	delete(c.flights, key)
	c.gens[key]++
	c.mu.Unlock()
	c.local.near.drop(key)
}

// Node is one API node's view: its L1 near-cache and its hot-key counter.
type Node struct {
	cache *MenuCache
	near  *nearCache
	hot   *HotKeys
}

// NewNode creates another API node in front of the same L2.
func (c *MenuCache) NewNode() *Node {
	return &Node{cache: c, near: &nearCache{m: map[string]nearEntry{}},
		hot: &HotKeys{Threshold: c.cfg.HotThreshold, Window: c.cfg.HotWindow, cur: map[string]int{}, prev: map[string]int{}}}
}

// LocalNode is the node used by GetOrLoad.
func (c *MenuCache) LocalNode() *Node { return c.local }

// ReadNear counts the request for hot-key detection and answers from L1 if
// the key is hot and cached there.
func (n *Node) ReadNear(key string, now time.Time) ([]byte, bool) {
	n.hot.Touch(key, now)
	if n.cache.cfg.NearTTL <= 0 || n.cache.cfg.TTL <= 0 {
		return nil, false
	}
	if v, ok := n.near.get(key, now); ok {
		n.cache.mu.Lock()
		n.cache.Stats[NearHit]++
		n.cache.mu.Unlock()
		return v, true
	}
	return nil, false
}

// Keep stores a value in L1 if the key is hot on this node.
func (n *Node) Keep(key string, val []byte, now time.Time) {
	if n.cache.cfg.NearTTL > 0 && n.cache.cfg.TTL > 0 && n.hot.IsHot(key, now) {
		n.near.put(key, val, now.Add(n.cache.cfg.NearTTL))
	}
}

// HotKeys reports whether this node sees a key as hot.
func (n *Node) HotKeys(now time.Time) []string { return n.hot.Hot(now) }

// safeLoad turns a panic of load into an error, so that the flight is always
// completed; otherwise every later reader of the key would wait for ever.
func safeLoad(load func() ([]byte, error)) (val []byte, err error) {
	defer func() {
		if p := recover(); p != nil {
			val, err = nil, fmt.Errorf("menu load panicked: %v", p)
		}
	}()
	return load()
}

// GetOrLoad is the synchronous read path of the HTTP service: L1, then L2
// (fresh, stale with a background refresh, coalesced wait, or load).
func (c *MenuCache) GetOrLoad(ctx context.Context, key string, now func() time.Time, load func() ([]byte, error)) ([]byte, CacheOutcome, error) {
	n := c.local
	if v, ok := n.ReadNear(key, now()); ok {
		return v, NearHit, nil
	}
	v, out, fl, leader := c.Lookup(key, now())
	switch out {
	case Hit:
		n.Keep(key, v, now())
		return v, out, nil
	case StaleHit:
		if leader {
			go func() {
				nv, err := safeLoad(load)
				c.Complete(key, nv, err, now(), fl)
			}()
		}
		return v, out, nil
	case Coalesced:
		select {
		case <-fl.done:
			return fl.val, out, fl.err
		case <-ctx.Done():
			return nil, out, ctx.Err()
		}
	}
	nv, err := safeLoad(load)
	if c.Complete(key, nv, err, now(), fl) {
		n.Keep(key, nv, now())
	}
	return nv, Miss, err
}

type nearEntry struct {
	val   []byte
	until time.Time
}

type nearCache struct {
	mu sync.Mutex
	m  map[string]nearEntry
}

func (n *nearCache) get(k string, now time.Time) ([]byte, bool) {
	n.mu.Lock()
	defer n.mu.Unlock()
	e, ok := n.m[k]
	if !ok || !now.Before(e.until) {
		return nil, false
	}
	return e.val, true
}

func (n *nearCache) put(k string, v []byte, until time.Time) {
	n.mu.Lock()
	n.m[k] = nearEntry{val: v, until: until}
	n.mu.Unlock()
}

func (n *nearCache) drop(k string) {
	n.mu.Lock()
	delete(n.m, k)
	n.mu.Unlock()
}

// HotKeys counts reads per key in fixed windows; a key is hot when the
// current or the previous window reached Threshold.
type HotKeys struct {
	mu        sync.Mutex
	Threshold int
	Window    time.Duration
	start     time.Time
	cur, prev map[string]int
}

func (h *HotKeys) roll(now time.Time) {
	if h.Window <= 0 {
		return
	}
	if h.start.IsZero() {
		h.start = now.Truncate(h.Window)
	}
	for !now.Before(h.start.Add(h.Window)) {
		h.prev, h.cur = h.cur, map[string]int{}
		h.start = h.start.Add(h.Window)
		if now.Sub(h.start) > 2*h.Window {
			h.prev = map[string]int{}
			h.start = now.Truncate(h.Window)
		}
	}
}

// Touch counts one read.
func (h *HotKeys) Touch(key string, now time.Time) {
	h.mu.Lock()
	defer h.mu.Unlock()
	h.roll(now)
	h.cur[key]++
}

// IsHot reports whether key is hot at now.
func (h *HotKeys) IsHot(key string, now time.Time) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	h.roll(now)
	return h.Threshold > 0 && (h.cur[key] >= h.Threshold || h.prev[key] >= h.Threshold)
}

// Hot returns the hot keys at now, sorted.
func (h *HotKeys) Hot(now time.Time) []string {
	h.mu.Lock()
	defer h.mu.Unlock()
	h.roll(now)
	set := map[string]bool{}
	for k, n := range h.cur {
		if n >= h.Threshold {
			set[k] = true
		}
	}
	for k, n := range h.prev {
		if n >= h.Threshold {
			set[k] = true
		}
	}
	return sortedKeys(set)
}
