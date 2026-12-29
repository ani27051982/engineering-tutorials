// Partitioning breakers: one breaker per host, or one per endpoint (host,
// method and route template), created on first use, capped in number, and
// pruned when hosts leave the pool.
//
// Author: Animesh Kumar Dubey

package breaker

import (
	"hash/fnv"
	"math/rand/v2"
	"regexp"
	"sort"
	"strings"
	"sync"
)

// Scope says how calls are split between breakers.
type Scope int

// The two scopes.
const (
	// PerHost: one breaker per dependency host. One broken endpoint opens
	// the breaker for every endpoint of that host.
	PerHost Scope = iota
	// PerEndpoint: one breaker per host, method and route template. A
	// broken /search does not block a healthy /profile on the same host.
	PerEndpoint
)

// String returns host or endpoint.
func (s Scope) String() string {
	if s == PerEndpoint {
		return "endpoint"
	}
	return "host"
}

// Key returns the breaker key of a call under this scope. route must be a
// route template such as /price/{sku}, never a raw path: pass a raw path
// through RouteTemplate first.
func (s Scope) Key(host, method, route string) string {
	if s == PerHost {
		return host
	}
	return host + " " + method + " " + route
}

var (
	reNumeric = regexp.MustCompile(`^[0-9]+$`)
	reUUID    = regexp.MustCompile(`^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$`)
	reHexID   = regexp.MustCompile(`^[0-9a-fA-F]{16,}$`)
	reSKU     = regexp.MustCompile(`^[a-zA-Z]+-[0-9]+$`)
)

// RouteTemplate turns a concrete path into its route, replacing segments
// that look like identifiers with {id}: /users/42/orders becomes
// /users/{id}/orders. Without this, a per-endpoint breaker keyed by the raw
// path creates one breaker per user, each with a nearly empty window that
// never reaches MinimumCalls, and memory grows without bound.
func RouteTemplate(path string) string {
	if i := strings.IndexAny(path, "?#"); i >= 0 {
		path = path[:i]
	}
	parts := strings.Split(path, "/")
	for i, p := range parts {
		if reNumeric.MatchString(p) || reUUID.MatchString(p) || reHexID.MatchString(p) || reSKU.MatchString(p) {
			parts[i] = "{id}"
		}
	}
	return strings.Join(parts, "/")
}

// OverflowKey is the shared breaker used when a Group is full and every
// breaker in it is busy (not closed). It is the only one that may exist on
// top of the cap.
const OverflowKey = "~overflow"

// Group holds one breaker per key, all built from the same Config. It is
// safe for concurrent use.
type Group struct {
	base    Config
	maxKeys int
	seed    uint64

	mu   sync.Mutex
	m    map[string]*groupEntry
	tick uint64 // logical time for least-recently-used eviction
}

type groupEntry struct {
	b        *Breaker
	lastUsed uint64
}

// NewGroup creates a group. maxKeys caps the number of breakers (0 means
// 1,000); seed seeds each breaker's jitter (each gets its own *rand.Rand
// derived from seed and its key, so breakers never share a random source).
// The key is the same on every client instance, so the seed must differ
// between instances or they all draw the same jitter. base must be valid:
// check it with New first, because Get panics on a config that New refuses.
func NewGroup(base Config, maxKeys int, seed uint64) *Group {
	if maxKeys <= 0 {
		maxKeys = 1000
	}
	return &Group{base: base, maxKeys: maxKeys, seed: seed, m: map[string]*groupEntry{}}
}

// Get returns the breaker for key, creating it if needed. When the group is
// full it evicts the least recently used closed breaker; if none is closed
// it returns the shared overflow breaker instead of growing.
func (g *Group) Get(key string) *Breaker {
	g.mu.Lock()
	defer g.mu.Unlock()
	g.tick++
	if e, ok := g.m[key]; ok {
		e.lastUsed = g.tick
		return e.b
	}
	if len(g.m) >= g.maxKeys {
		if !g.evictLocked() {
			if e, ok := g.m[OverflowKey]; ok {
				e.lastUsed = g.tick
				return e.b
			}
			// The overflow breaker may exceed the cap by one, deliberately.
			key = OverflowKey
		}
	}
	cfg := g.base
	cfg.Name = key
	if cfg.OpenJitter > 0 {
		h := fnv.New64a()
		_, _ = h.Write([]byte(key))
		cfg.Rand = rand.New(rand.NewPCG(g.seed, h.Sum64()))
	}
	b := MustNew(cfg)
	g.m[key] = &groupEntry{b: b, lastUsed: g.tick}
	return b
}

// evictLocked removes the least recently used closed breaker. An open or
// half-open breaker is never evicted: forgetting it would send full
// traffic to a dependency that is known to be failing. It must not fire
// events, because g.mu is held and a hook may use the group.
func (g *Group) evictLocked() bool {
	victim := ""
	var oldest uint64
	for k, e := range g.m {
		if k == OverflowKey || !e.b.isClosed() {
			continue
		}
		if victim == "" || e.lastUsed < oldest || (e.lastUsed == oldest && k < victim) {
			victim, oldest = k, e.lastUsed
		}
	}
	if victim == "" {
		return false
	}
	delete(g.m, victim)
	return true
}

// Retain drops the breakers whose host is not in hosts (for example after
// service discovery removed an instance), and returns the removed keys. A
// key belongs to a host if it equals the host or starts with "host ".
func (g *Group) Retain(hosts []string) []string {
	keep := map[string]bool{}
	for _, h := range hosts {
		keep[h] = true
	}
	g.mu.Lock()
	defer g.mu.Unlock()
	var removed []string
	for k := range g.m {
		host, _, _ := strings.Cut(k, " ")
		if k != OverflowKey && !keep[host] {
			removed = append(removed, k)
			delete(g.m, k)
		}
	}
	sort.Strings(removed)
	return removed
}

// Keys returns the current keys, sorted.
func (g *Group) Keys() []string {
	g.mu.Lock()
	defer g.mu.Unlock()
	out := make([]string, 0, len(g.m))
	for k := range g.m {
		out = append(out, k)
	}
	sort.Strings(out)
	return out
}

// Snapshots returns a snapshot of every breaker, sorted by name.
func (g *Group) Snapshots() []Snapshot {
	g.mu.Lock()
	bs := make([]*Breaker, 0, len(g.m))
	for _, e := range g.m {
		bs = append(bs, e.b)
	}
	g.mu.Unlock()
	out := make([]Snapshot, len(bs))
	for i, b := range bs {
		out[i] = b.Snapshot()
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Name < out[j].Name })
	return out
}
