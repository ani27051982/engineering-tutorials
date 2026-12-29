// Package distributed runs rate limiting across a fleet of gateway nodes
// that share state in a central store.
//
// The store (Store) stands in for one Redis node: every method is one
// atomic "script", like a Lua script run with EVALSHA, and the store reads
// time from its own clock (Redis TIME) unless a caller insists on sending
// its own timestamp. Cluster splits keys over several stores by hash slot,
// exactly like Redis Cluster. Strategies (strategies.go) are what each
// gateway node runs: a central counter, a central GCRA, local buckets that
// sync periodically, or a static local split. Guard (guard.go) wraps every
// store call with a timeout, a circuit breaker and a fail-open, fail-closed
// or fail-to-local policy.
//
// Author: Animesh Kumar Dubey
package distributed

import (
	"errors"
	"strconv"
	"sync"
	"time"

	ratelimit "tutorials/system-design/rate-limiting"
)

// ErrCrossSlot is returned when one atomic call names keys that live on
// different shards (Redis answers CROSSSLOT). Keys that must be updated
// together share a hash tag, for example rl:{acme}:tenant and rl:{acme}:user:7.
var ErrCrossSlot = errors.New("CROSSSLOT keys in request don't hash to the same slot")

// Cell is one limit inside a multi-key GCRA call.
type Cell struct {
	Key    string
	Policy ratelimit.GCRAPolicy
}

// Backend is what a gateway node can ask of the shared state. Store (one
// node) and Cluster (many shards) both implement it.
type Backend interface {
	// IncrWindow is the classic fixed-window script: if the counter for the
	// current window is below limit, INCR it and EXPIRE it; answer either way.
	IncrWindow(key string, limit int, window time.Duration, clientNow *time.Time) (ratelimit.Decision, error)
	// GCRA applies one request (cost) to every cell, all or nothing: if any
	// cell rejects, none is updated, so a request refused by the per-user
	// limit does not burn the tenant's quota. The int is the index of the
	// first cell that rejected, or -1.
	GCRA(cells []Cell, cost int, clientNow *time.Time) (ratelimit.Decision, int, error)
	// SyncBucket reports `used` tokens a node spent since its last sync at
	// `since` and returns the global credit left (negative means the fleet
	// overspent).
	SyncBucket(c Cell, used int, since time.Time, clientNow *time.Time) (time.Duration, error)
}

// Store is an in-memory, single-threaded (one mutex) key-value store with
// expiry: the stand-in for one Redis primary.
type Store struct {
	mu       sync.Mutex
	clock    ratelimit.Clock
	counters map[string]*counterCell
	tats     map[string]time.Time
	kv       map[string]int
	ops      int64
	sweepAt  int64
}

type counterCell struct {
	key      string // the caller's key, without the window: it decides the slot
	count    int
	expireAt time.Time
}

// NewStore returns an empty store whose scripts read time from clock.
func NewStore(clock ratelimit.Clock) *Store {
	return &Store{clock: clock, counters: map[string]*counterCell{}, tats: map[string]time.Time{}, kv: map[string]int{}}
}

// Ops returns how many commands or scripts the store has run: its load.
func (s *Store) Ops() int64 {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.ops
}

// Keys returns how many keys the store holds (counters, GCRA cells, plain values).
func (s *Store) Keys() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return len(s.counters) + len(s.tats) + len(s.kv)
}

func (s *Store) now(clientNow *time.Time) time.Time {
	if clientNow != nil {
		return *clientNow
	}
	return s.clock.Now()
}

// tatGrace is how long a GCRA key is kept after its TAT has passed. A plain
// GCRA key could go at once, since a TAT in the past decides exactly like a
// missing one. The rest is for a sync whose spending began a little earlier
// (SyncBucket's since) and for demo callers that send an older timestamp.
const tatGrace = 10 * time.Second

// begin counts one command and occasionally drops expired window counters
// and idle GCRA keys, like Redis' active expiry cycle, so memory stays
// bounded by the keys in use. The next sweep comes after at least as many
// commands as there are keys left, so sweeping costs O(1) per command on
// average.
func (s *Store) begin() {
	s.ops++
	if s.ops < s.sweepAt {
		return
	}
	now := s.clock.Now()
	for k, c := range s.counters {
		if !now.Before(c.expireAt) {
			delete(s.counters, k)
		}
	}
	for k, tat := range s.tats {
		if tat.Add(tatGrace).Before(now) {
			delete(s.tats, k)
		}
	}
	s.sweepAt = s.ops + max(4096, int64(len(s.counters)+len(s.tats)))
}

// IncrWindow implements Backend. The window index is part of the key
// (rl:acme:1767225600), as in the usual Redis recipe, so the window comes
// from whichever clock computes it: that is what makes client timestamps
// with clock skew dangerous (see TestClientTimestampsWithSkewOverAdmit).
func (s *Store) IncrWindow(key string, limit int, window time.Duration, clientNow *time.Time) (ratelimit.Decision, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.begin()
	now := s.now(clientNow)
	start := now.Truncate(window)
	full := key + ":" + strconv.FormatInt(start.UnixNano()/int64(window), 10)
	c, ok := s.counters[full]
	if !ok || !s.clock.Now().Before(c.expireAt) {
		c = &counterCell{key: key, expireAt: s.clock.Now().Add(2 * window)}
		s.counters[full] = c
	}
	reset := start.Add(window).Sub(now)
	if c.count >= limit {
		return ratelimit.Decision{Limit: limit, RetryAfter: reset, Reset: reset}, nil
	}
	c.count++
	return ratelimit.Decision{Allowed: true, Limit: limit, Remaining: limit - c.count, Reset: reset}, nil
}

// GCRA implements Backend for a single store (all keys are local).
func (s *Store) GCRA(cells []Cell, cost int, clientNow *time.Time) (ratelimit.Decision, int, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.begin()
	now := s.now(clientNow)
	next := make([]time.Time, len(cells))
	var out ratelimit.Decision
	rejected := -1
	for i, c := range cells {
		var d ratelimit.Decision
		next[i], d = c.Policy.Step(s.tats[c.Key], now, cost)
		out = merge(out, d, i == 0)
		if !d.Allowed && rejected < 0 {
			rejected = i
		}
	}
	if rejected >= 0 {
		out.Allowed = false
		return out, rejected, nil // all or nothing: nothing is written
	}
	for i, c := range cells {
		s.tats[c.Key] = next[i]
	}
	return out, -1, nil
}

// merge folds one cell's decision into the overall answer: the tightest
// limit wins (fewest remaining, longest wait), and a cell that refuses beats
// one that allows, so the headers describe a limit that said no.
func merge(acc, d ratelimit.Decision, first bool) ratelimit.Decision {
	if first {
		return d
	}
	if !d.Allowed && (acc.Allowed || d.RetryAfter > acc.RetryAfter) {
		acc.RetryAfter = d.RetryAfter
	}
	if d.Remaining < acc.Remaining || acc.Allowed && !d.Allowed {
		acc.Remaining, acc.Limit = d.Remaining, d.Limit
	}
	acc.Allowed = acc.Allowed && d.Allowed
	acc.Reset = max(acc.Reset, d.Reset)
	return acc
}

// SyncBucket implements Backend. The global bucket is stored as a GCRA TAT
// too; spending never fails here (the tokens were already spent on the
// node), so the TAT may run ahead of now + burst: that is the fleet's debt.
//
// The spending happened between `since` and now, so an idle bucket is
// clamped to `since`, not to now: clamping to now would ignore the refill
// earned while those tokens were being spent and charge the node twice.
// (That bug made a single node at exactly the limit admit 550 of 1,000 at
// a 1 s sync interval; see TestRegression_SyncChargesSpendingWindowNotNow.)
func (s *Store) SyncBucket(c Cell, used int, since time.Time, clientNow *time.Time) (time.Duration, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.begin()
	now := s.now(clientNow)
	tat := s.tats[c.Key]
	if since.After(now) {
		since = now
	}
	if tat.Before(since) {
		tat = since
	}
	tat = tat.Add(time.Duration(used) * c.Policy.Period)
	s.tats[c.Key] = tat
	full := time.Duration(c.Policy.Burst) * c.Policy.Period
	return min(full, full-tat.Sub(now)), nil // a bucket never holds more than the burst
}

// Get and Set are plain commands, used only to show why the check and the
// increment must happen in one atomic script (see NaiveCounter).
func (s *Store) Get(key string) int {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.begin()
	return s.kv[key]
}

// Set stores v under key.
func (s *Store) Set(key string, v int) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.begin()
	s.kv[key] = v
}

// take removes and returns the GCRA and counter state of the keys that match,
// and put stores it again; Cluster uses them to migrate slots between shards
// (Redis MIGRATE).
func (s *Store) take(match func(string) bool) (map[string]time.Time, map[string]*counterCell) {
	s.mu.Lock()
	defer s.mu.Unlock()
	tats, counters := map[string]time.Time{}, map[string]*counterCell{}
	for k, v := range s.tats {
		if match(k) {
			tats[k] = v
			delete(s.tats, k)
		}
	}
	for k, v := range s.counters {
		if match(v.key) { // not k: the window in it would change the slot
			counters[k] = v
			delete(s.counters, k)
		}
	}
	return tats, counters
}

func (s *Store) put(tats map[string]time.Time, counters map[string]*counterCell) {
	s.mu.Lock()
	defer s.mu.Unlock()
	for k, v := range tats {
		s.tats[k] = v
	}
	for k, v := range counters {
		s.counters[k] = v
	}
}
