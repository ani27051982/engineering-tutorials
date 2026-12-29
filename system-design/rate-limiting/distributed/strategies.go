// The four ways a fleet of gateway nodes can enforce one limit per key,
// plus the broken read-then-write counter they all exist to avoid.
//
// Author: Animesh Kumar Dubey

package distributed

import (
	"math"
	"sort"
	"sync"
	"time"

	ratelimit "tutorials/system-design/rate-limiting"
)

// Strategy is what one gateway node runs for every request.
type Strategy interface {
	Name() string
	// Decide answers for key at the node's own time now.
	Decide(key string, now time.Time) Result
}

// Syncer is implemented by strategies that need a periodic background tick.
type Syncer interface {
	Sync(now time.Time)
}

func clientTime(use bool, now time.Time) *time.Time {
	if use {
		return &now
	}
	return nil
}

// CentralCounter is approach (a): one atomic check-and-increment per
// request against the shared store (a fixed window in a Lua script). Exact
// per window, one round trip per request, all load on the store.
type CentralCounter struct {
	G      *Guard
	Limit  int
	Window time.Duration
	// ClientTime sends the node's clock to the script instead of letting
	// the store use its own. Only for demonstrating clock skew: never do it.
	ClientTime bool
}

// Name implements Strategy.
func (c *CentralCounter) Name() string { return "central-counter" }

// Decide implements Strategy.
func (c *CentralCounter) Decide(key string, now time.Time) Result {
	ct := clientTime(c.ClientTime, now)
	return c.G.Do(now, key, func(b Backend) (ratelimit.Decision, error) {
		return b.IncrWindow(key, c.Limit, c.Window, ct)
	})
}

// CentralGCRA is approach (c): GCRA in the store, one int64 per key. Exact
// and smooth (no window-edge burst), one round trip per request.
//
// CacheDenials keeps a rejection on the node until its Retry-After has
// passed: no request for that key can succeed before then (other nodes'
// traffic only pushes the moment later), so answering those locally is
// exact and takes an abusive hot key's rejected traffic off the store.
type CentralGCRA struct {
	G            *Guard
	Policy       ratelimit.GCRAPolicy
	CacheDenials bool
	ClientTime   bool

	mu      sync.Mutex
	denied  map[string]denial
	sweepAt int // clean denied when it reaches this size
}

type denial struct{ until, reset time.Time }

// Name implements Strategy.
func (c *CentralGCRA) Name() string { return "central-gcra" }

// Decide implements Strategy.
func (c *CentralGCRA) Decide(key string, now time.Time) Result {
	if c.CacheDenials {
		c.mu.Lock()
		no, ok := c.denied[key]
		c.mu.Unlock()
		if ok && now.Before(no.until) {
			return Result{Decision: ratelimit.Decision{Limit: c.Policy.Burst, RetryAfter: no.until.Sub(now),
				Reset: no.reset.Sub(now)}, Outcome: LocalOnly}
		}
	}
	r := c.decide(key, now)
	if c.CacheDenials && r.Outcome == FromStore && !r.Decision.Allowed {
		c.remember(key, denial{now.Add(r.Decision.RetryAfter), now.Add(r.Decision.Reset)}, now)
	}
	return r
}

// minSweep is the size below which the per-key maps of a node are not
// cleaned.
const minSweep = 1024

// remember stores a refusal. When the map has doubled since the last time it
// first drops the refusals that are over, so it holds about as many keys as
// are being refused now, not every key ever refused.
func (c *CentralGCRA) remember(key string, no denial, now time.Time) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.denied == nil {
		c.denied, c.sweepAt = map[string]denial{}, minSweep
	}
	if len(c.denied) >= c.sweepAt {
		for k, d := range c.denied {
			if !now.Before(d.until) {
				delete(c.denied, k)
			}
		}
		c.sweepAt = max(minSweep, 2*len(c.denied))
	}
	c.denied[key] = no
}

func (c *CentralGCRA) decide(key string, now time.Time) Result {
	ct := clientTime(c.ClientTime, now)
	cell := Cell{Key: key, Policy: c.Policy}
	return c.G.Do(now, key, func(b Backend) (ratelimit.Decision, error) {
		d, _, err := b.GCRA([]Cell{cell}, 1, ct)
		return d, err
	})
}

// LocalSync is approach (b): each node keeps a local token bucket for the
// key and, every Interval, pushes what it spent to the store and pulls the
// fleet-wide balance (Kong's sync_rate, Envoy's quota-based designs). No
// store call on the request path, Nodes/Interval store calls per key per
// second instead of one per request; the price is accuracy: between syncs
// a node does not see what the other nodes spent.
//
// Share is the fraction of the global bucket a node assumes it owns: 1
// ("optimistic": each node may use everything that is left, over-admits by
// up to Nodes times between syncs) or 1/Nodes ("split": never over-admits
// much, but under-admits when traffic is uneven across nodes).
type LocalSync struct {
	G        *Guard
	Policy   ratelimit.GCRAPolicy
	Interval time.Duration
	Share    float64

	mu   sync.Mutex
	keys map[string]*syncState
}

type syncState struct {
	credit time.Duration // tokens * Period this node believes it may spend
	last   time.Time
	used   int       // tokens spent since the last successful sync
	since  time.Time // when that spending started
	seen   time.Time // the last request for this key on this node
}

// activeSyncs is how many intervals a key keeps being synced after its last
// request on a node, so an idle node still learns what the others spent
// before its next request arrives.
const activeSyncs = 10

// Name implements Strategy.
func (l *LocalSync) Name() string { return "local-sync" }

func (l *LocalSync) scaled(d time.Duration) time.Duration {
	if l.Share >= 1 {
		return d
	}
	v := float64(d) * l.Share
	return time.Duration(v)
}

// overShare is the opposite of scaled: how long this node needs to earn d.
func (l *LocalSync) overShare(d time.Duration) time.Duration {
	if l.Share <= 0 || l.Share >= 1 {
		return d
	}
	return time.Duration(math.Ceil(float64(d) / l.Share))
}

// Decide implements Strategy.
func (l *LocalSync) Decide(key string, now time.Time) Result {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.keys == nil {
		l.keys = map[string]*syncState{}
	}
	full := l.scaled(time.Duration(l.Policy.Burst) * l.Policy.Period)
	s, ok := l.keys[key]
	if !ok {
		s = &syncState{credit: full, last: now, since: now}
		l.keys[key] = s
	}
	if el := now.Sub(s.last); el > 0 {
		s.credit = min(full, s.credit+l.scaled(el))
		s.last = now
	}
	s.seen = now
	p := l.Policy.Period
	if s.credit < p {
		return Result{Decision: ratelimit.Decision{Limit: l.Policy.Burst, RetryAfter: l.overShare(p - s.credit),
			Reset: l.overShare(full - s.credit)}, Outcome: LocalOnly}
	}
	if s.used == 0 {
		// Not the last sync: that may be long ago, and the store would then
		// count refill from a time when the bucket was already full.
		s.since = now
	}
	s.credit -= p
	s.used++
	return Result{Decision: ratelimit.Decision{Allowed: true, Limit: l.Policy.Burst, Remaining: int(s.credit / p),
		Reset: l.overShare(full - s.credit)}, Outcome: LocalOnly}
}

// Sync implements Syncer: one store call per key this node spent tokens
// on, or saw a request for, in the last activeSyncs intervals. A failed
// sync keeps the spent count for the next attempt and the node carries on
// with its local view (it degrades to a local limiter). If that sync did run
// on the store and only its answer was late, the store charges those tokens
// twice: the fleet is then stricter than it should be until the refill has
// made up for it.
//
// A key that has gone quiet and whose local bucket is full again is dropped:
// a new entry would start in the same state.
//
// Run Sync from one goroutine per node.
func (l *LocalSync) Sync(now time.Time) {
	full := l.scaled(time.Duration(l.Policy.Burst) * l.Policy.Period)
	l.mu.Lock()
	keys := make([]string, 0, len(l.keys))
	for k, s := range l.keys {
		if s.used > 0 || now.Sub(s.seen) <= activeSyncs*l.Interval {
			keys = append(keys, k)
		} else if s.credit+l.scaled(now.Sub(s.last)) >= full {
			delete(l.keys, k)
		}
	}
	l.mu.Unlock()
	sort.Strings(keys) // deterministic store call order
	for _, k := range keys {
		l.mu.Lock()
		used, since := l.keys[k].used, l.keys[k].since
		l.mu.Unlock()
		var level time.Duration
		_, _, _, ok := l.G.Try(now, func(b Backend) (ratelimit.Decision, error) {
			var err error
			level, err = b.SyncBucket(Cell{Key: k, Policy: l.Policy}, used, since, nil)
			return ratelimit.Decision{}, err
		})
		if !ok {
			continue
		}
		l.mu.Lock()
		s := l.keys[k]
		// Requests decided during the call stay counted, and the level does
		// not know about them yet, so they come off the new credit too.
		s.used -= used
		credit := l.scaled(level) - time.Duration(s.used)*l.Policy.Period
		if l.Share <= 0 || l.Share >= 1 {
			// The others can only have spent more, so the answer can lower
			// this node's credit but never raise it. A raise would be refill
			// that a full bucket wasted: the store charges everything from
			// since and cannot know when the bucket was full in between.
			credit = min(credit, s.credit+max(0, now.Sub(s.last)))
		}
		s.credit = credit
		s.last, s.since = now, now
		l.mu.Unlock()
	}
}

// Hybrid is exact for most keys and approximate for hot ones: a key that
// this node sees more than HotAbove times per second is served by Approx
// (local buckets synced in the background) until its rate falls below half
// of that; every other key goes to Exact (one store call per request).
//
// This is the hot-key answer for a sharded store: one tenant sending 9,000
// req/s puts 9,000 calls a second on the single shard that owns its slot,
// however many shards there are. Served locally, it costs Nodes/Interval
// sync calls instead. Both paths update the same GCRA cell in the store
// (SyncBucket and GCRA share the TAT), so a key can move between them.
type Hybrid struct {
	Exact    Strategy
	Approx   *LocalSync
	HotAbove float64

	mu      sync.Mutex
	rates   map[string]*rateWindow
	sweepAt int // clean rates when it reaches this size
}

type rateWindow struct {
	start     time.Time
	count     int
	lastCount int
	hot       bool
}

// Name implements Strategy.
func (h *Hybrid) Name() string { return "hybrid" }

// Hot reports whether key is currently on the approximate path.
func (h *Hybrid) Hot(key string) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	w := h.rates[key]
	return w != nil && w.hot
}

// Decide implements Strategy.
func (h *Hybrid) Decide(key string, now time.Time) Result {
	h.mu.Lock()
	if h.rates == nil {
		h.rates, h.sweepAt = map[string]*rateWindow{}, minSweep
	}
	w := h.rates[key]
	if w == nil {
		if len(h.rates) >= h.sweepAt {
			for k, old := range h.rates {
				if now.Sub(old.start) >= 2*time.Second { // decides like a new entry
					delete(h.rates, k)
				}
			}
			h.sweepAt = max(minSweep, 2*len(h.rates))
		}
		w = &rateWindow{start: now.Truncate(time.Second)}
		h.rates[key] = w
	}
	if el := now.Sub(w.start); el >= time.Second {
		w.lastCount, w.count = w.count, 0
		if el >= 2*time.Second {
			w.lastCount = 0
		}
		w.start = now.Truncate(time.Second)
		switch {
		case !w.hot && float64(w.lastCount) > h.HotAbove:
			w.hot = true
		case w.hot && float64(w.lastCount) < h.HotAbove/2:
			w.hot = false
		}
	}
	w.count++
	hot := w.hot
	h.mu.Unlock()
	if hot {
		return h.Approx.Decide(key, now)
	}
	return h.Exact.Decide(key, now)
}

// Sync implements Syncer for the hot keys.
func (h *Hybrid) Sync(now time.Time) { h.Approx.Sync(now) }

// LocalSplit is the baseline with no coordination at all: every node
// enforces limit/Nodes on its own. Zero store load and zero added latency,
// exact when a load balancer spreads each key evenly, and wrong (too
// strict) as soon as one node gets more of a key's traffic than the others.
type LocalSplit struct {
	L ratelimit.Limiter
}

// NewLocalSplit builds the per-node limiter for a fleet of nodes.
func NewLocalSplit(p ratelimit.GCRAPolicy, nodes int, clock ratelimit.Clock) *LocalSplit {
	burst := max(1, (p.Burst+nodes-1)/nodes)
	rate := float64(time.Second) / float64(p.Period) / float64(nodes)
	return &LocalSplit{L: ratelimit.NewGCRA(burst, rate, clock)}
}

// Name implements Strategy.
func (l *LocalSplit) Name() string { return "local-split" }

// Decide implements Strategy.
func (l *LocalSplit) Decide(key string, _ time.Time) Result {
	return Result{Decision: l.L.Allow(key), Outcome: LocalOnly}
}

// NaiveCounter is the classic bug, kept so a test can show it: the node
// reads the counter, decides locally, then writes count+1. Two nodes that
// read the same value both admit, and one increment is lost. The fix is to
// do the check and the increment in one atomic script (CentralCounter), or
// to version the value and retry on conflict (WATCH/MULTI/EXEC).
type NaiveCounter struct {
	Store *Store
	Limit int
}

// Read is the first round trip.
func (n NaiveCounter) Read(key string) int { return n.Store.Get(key) }

// Commit is the second round trip: admit if what was read is under the
// limit, and write read+1 (overwriting anything written in between).
func (n NaiveCounter) Commit(key string, read int) bool {
	if read >= n.Limit {
		return false
	}
	n.Store.Set(key, read+1)
	return true
}
