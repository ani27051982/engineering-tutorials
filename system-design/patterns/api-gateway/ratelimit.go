// Per-client rate limiting with token buckets, and the two ways to make a
// limit hold across many gateway instances.
//
//   - LocalLimiter: one bucket per client in this instance's memory. Exact
//     with one instance; with N instances behind a load balancer a client
//     that spreads its connections gets up to N times its limit.
//   - SyncedLimiter: the same local buckets, plus a periodic exchange with a
//     shared store. Each instance reports how many requests it admitted per
//     client and drains its own buckets by what the others admitted. The
//     error shrinks with the sync interval; the hot path stays local.
//   - CentralLimiter: every decision is one atomic call to a central store
//     (Redis with a Lua script in practice). Exact, but every request pays a
//     network round trip and the store becomes a dependency of every call.
//
// Every method takes the time as an argument, so the simulation can drive
// the real code on a virtual clock.
//
// Author: Animesh Kumar Dubey

package gateway

import (
	"errors"
	"math"
	"sync"
	"time"
)

// Limits are a token bucket's refill rate (requests per second) and burst.
type Limits struct {
	Rate  float64 `json:"rate"`
	Burst float64 `json:"burst"`
}

// Decision is the answer for one request.
type Decision struct {
	Allowed    bool
	Remaining  float64
	RetryAfter time.Duration
	Limit      Limits
}

// Limiter decides whether a client may send one more request.
type Limiter interface {
	Allow(client, tier string, now time.Time) Decision
}

// TokenBucket holds up to Burst tokens and refills at Rate per second. A
// request takes one token. Tokens may go negative (debt) when Drain removes
// what other instances admitted; the bucket then refuses until it refills.
type TokenBucket struct {
	Limits
	tokens float64
	last   time.Time
}

// NewTokenBucket starts full at now.
func NewTokenBucket(l Limits, now time.Time) *TokenBucket {
	return &TokenBucket{Limits: l, tokens: l.Burst, last: now}
}

func (b *TokenBucket) refill(now time.Time) {
	if now.After(b.last) {
		b.tokens = math.Min(b.Burst, b.tokens+now.Sub(b.last).Seconds()*b.Rate)
		b.last = now
	}
}

// Take takes one token if there is one.
func (b *TokenBucket) Take(now time.Time) Decision {
	b.refill(now)
	if b.tokens >= 1 {
		b.tokens--
		return Decision{Allowed: true, Remaining: math.Floor(b.tokens), Limit: b.Limits}
	}
	wait := time.Duration((1 - b.tokens) / b.Rate * float64(time.Second))
	return Decision{Allowed: false, RetryAfter: wait, Limit: b.Limits}
}

// Drain removes n tokens (what other instances admitted), allowing debt.
func (b *TokenBucket) Drain(now time.Time, n float64) {
	b.refill(now)
	b.tokens -= n
}

// Tokens returns the current balance.
func (b *TokenBucket) Tokens(now time.Time) float64 {
	b.refill(now)
	return b.tokens
}

// full reports whether the bucket has refilled completely, so forgetting
// it changes nothing (a new bucket starts full).
func (b *TokenBucket) full(now time.Time) bool {
	b.refill(now)
	return b.tokens >= b.Burst
}

// LocalLimiter keeps one bucket per client in memory.
type LocalLimiter struct {
	Default Limits
	Tiers   map[string]Limits // tier from the token's claims
	// MaxClients bounds memory: past it, buckets that have refilled are
	// forgotten (a full bucket carries no information).
	MaxClients int

	mu      sync.Mutex
	buckets map[string]*TokenBucket
}

// NewLocalLimiter creates a limiter with the given default limits.
func NewLocalLimiter(def Limits) *LocalLimiter {
	return &LocalLimiter{Default: def, MaxClients: 100_000, buckets: map[string]*TokenBucket{}}
}

func (l *LocalLimiter) limitsFor(tier string) Limits {
	if t, ok := l.Tiers[tier]; ok {
		return t
	}
	return l.Default
}

// bucket returns the client's bucket; callers hold l.mu.
func (l *LocalLimiter) bucket(client, tier string, now time.Time) *TokenBucket {
	b := l.buckets[client]
	if b == nil {
		if l.MaxClients > 0 && len(l.buckets) >= l.MaxClients {
			for k, old := range l.buckets {
				if old.full(now) {
					delete(l.buckets, k)
				}
			}
		}
		b = NewTokenBucket(l.limitsFor(tier), now)
		l.buckets[client] = b
	}
	return b
}

// Allow takes one token from the client's bucket.
func (l *LocalLimiter) Allow(client, tier string, now time.Time) Decision {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.bucket(client, tier, now).Take(now)
}

// Clients returns how many buckets are in memory.
func (l *LocalLimiter) Clients() int {
	l.mu.Lock()
	defer l.mu.Unlock()
	return len(l.buckets)
}

// ErrStoreDown is returned by a shared store that cannot be reached.
var ErrStoreDown = errors.New("rate-limit store unreachable")

// SyncStore is the shared state behind SyncedLimiter: per client, how many
// requests each instance has admitted in total. In production this is a
// Redis hash per client updated with HINCRBYFLOAT every sync interval.
type SyncStore struct {
	mu     sync.Mutex
	counts map[string]map[string]float64 // client -> instance -> admitted
	down   bool
	Calls  int // exchanges served, to show how cheap periodic sync is
}

// NewSyncStore creates an empty store.
func NewSyncStore() *SyncStore { return &SyncStore{counts: map[string]map[string]float64{}} }

// SetDown makes the store fail (or recover), for failure tests.
func (s *SyncStore) SetDown(down bool) {
	s.mu.Lock()
	s.down = down
	s.mu.Unlock()
}

// Exchange adds this instance's new counts and returns, for each client in
// clients, how many requests all the other instances have admitted in total.
func (s *SyncStore) Exchange(instance string, deltas map[string]float64, clients []string) (map[string]float64, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.down {
		return nil, ErrStoreDown
	}
	s.Calls++
	for c, d := range deltas {
		m := s.counts[c]
		if m == nil {
			m = map[string]float64{}
			s.counts[c] = m
		}
		m[instance] += d
	}
	out := make(map[string]float64, len(clients))
	for _, c := range clients {
		total := 0.0
		for inst, v := range s.counts[c] {
			if inst != instance {
				total += v
			}
		}
		out[c] = total
	}
	return out, nil
}

// SyncedLimiter is a LocalLimiter that, every Interval, reports what it
// admitted and drains its buckets by what the other instances admitted. In
// steady state the instances share one budget; between syncs each can
// overshoot by at most what it admits in one interval.
type SyncedLimiter struct {
	Local    *LocalLimiter
	Store    *SyncStore
	Instance string
	Interval time.Duration

	mu         sync.Mutex
	pending    map[string]float64
	lastOthers map[string]float64
	lastSync   time.Time
	SyncErrors int
}

// NewSyncedLimiter creates one instance's limiter.
func NewSyncedLimiter(instance string, def Limits, store *SyncStore, interval time.Duration) *SyncedLimiter {
	return &SyncedLimiter{Local: NewLocalLimiter(def), Store: store, Instance: instance, Interval: interval,
		pending: map[string]float64{}, lastOthers: map[string]float64{}}
}

// Allow decides locally and remembers the admission for the next sync.
// It also syncs when the interval has passed, so a quiet gateway with no
// background goroutine still converges.
func (s *SyncedLimiter) Allow(client, tier string, now time.Time) Decision {
	if s.Interval > 0 && !now.Before(s.lastSync.Add(s.Interval)) {
		s.Sync(now)
	}
	d := s.Local.Allow(client, tier, now)
	if d.Allowed {
		s.mu.Lock()
		s.pending[client]++
		s.mu.Unlock()
	}
	return d
}

// Sync exchanges counts with the store. If the store is down the counts
// are kept for the next try and the limiter runs on local buckets alone
// (fail open: accuracy degrades to N times the limit, but nobody is
// wrongly refused because of an outage of the limiter itself).
func (s *SyncedLimiter) Sync(now time.Time) {
	s.mu.Lock()
	s.lastSync = now
	deltas := s.pending
	s.pending = map[string]float64{}
	s.mu.Unlock()

	s.Local.mu.Lock()
	clients := sortedKeys(s.Local.buckets)
	s.Local.mu.Unlock()

	others, err := s.Store.Exchange(s.Instance, deltas, clients)
	if err != nil {
		s.mu.Lock()
		for c, d := range deltas {
			s.pending[c] += d
		}
		s.SyncErrors++
		s.mu.Unlock()
		return
	}
	s.mu.Lock()
	drains := map[string]float64{}
	for _, c := range clients {
		prev, seen := s.lastOthers[c]
		s.lastOthers[c] = others[c]
		if seen && others[c] > prev {
			drains[c] = others[c] - prev
		}
	}
	s.mu.Unlock()
	s.Local.mu.Lock()
	for c, d := range drains {
		if b := s.Local.buckets[c]; b != nil {
			b.Drain(now, d)
		}
	}
	s.Local.mu.Unlock()
}

// CentralStore is one token bucket per client in a shared service. Every
// Take is a network round trip in production.
type CentralStore struct {
	mu      sync.Mutex
	buckets map[string]*TokenBucket
	down    bool
	Calls   int
}

// NewCentralStore creates an empty store.
func NewCentralStore() *CentralStore { return &CentralStore{buckets: map[string]*TokenBucket{}} }

// SetDown makes the store fail (or recover).
func (c *CentralStore) SetDown(down bool) {
	c.mu.Lock()
	c.down = down
	c.mu.Unlock()
}

// Take takes one token for client atomically.
func (c *CentralStore) Take(client string, l Limits, now time.Time) (Decision, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.down {
		return Decision{}, ErrStoreDown
	}
	c.Calls++
	b := c.buckets[client]
	if b == nil {
		b = NewTokenBucket(l, now)
		c.buckets[client] = b
	}
	return b.Take(now), nil
}

// CentralLimiter asks the central store for every request. When the store
// is down it falls back to a local bucket with 1/Instances of the limit,
// which is exact only if the load balancer spreads the client evenly.
type CentralLimiter struct {
	Store     *CentralStore
	Default   Limits
	Tiers     map[string]Limits
	Instances int

	once      sync.Once
	fallback  *LocalLimiter
	Fallbacks int
	mu        sync.Mutex
}

// NewCentralLimiter creates one instance's view of the central limiter.
func NewCentralLimiter(store *CentralStore, def Limits, instances int) *CentralLimiter {
	return &CentralLimiter{Store: store, Default: def, Instances: instances}
}

// Allow asks the store, or the local fallback if the store is down.
func (c *CentralLimiter) Allow(client, tier string, now time.Time) Decision {
	l := c.Default
	if t, ok := c.Tiers[tier]; ok {
		l = t
	}
	d, err := c.Store.Take(client, l, now)
	if err == nil {
		return d
	}
	c.once.Do(func() {
		n := math.Max(1, float64(c.Instances))
		c.fallback = NewLocalLimiter(Limits{Rate: c.Default.Rate / n, Burst: math.Max(1, c.Default.Burst/n)})
	})
	c.mu.Lock()
	c.Fallbacks++
	c.mu.Unlock()
	return c.fallback.Allow(client, "", now)
}
