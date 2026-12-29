// Per-client rate limiting with token buckets, and the two ways to make a
// limit hold across many gateway instances.
//
//   - LocalLimiter: one bucket per client in this instance's memory. Exact
//     with one instance; with N instances behind a load balancer a client
//     that spreads its connections gets up to N times its limit.
//   - SyncedLimiter: the same local buckets, plus a periodic exchange with a
//     shared store. Each instance reports how many requests it admitted per
//     client and drains its own buckets by what the others admitted. The
//     error shrinks with the sync interval; the hot path stays local. A
//     client that is new to an instance starts there with a full bucket.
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
	// spilled counts the tokens that refilled into a full bucket and were
	// lost since the last Drain or settle.
	spilled float64
}

// NewTokenBucket starts full at now.
func NewTokenBucket(l Limits, now time.Time) *TokenBucket {
	return &TokenBucket{Limits: l, tokens: l.Burst, last: now}
}

func (b *TokenBucket) refill(now time.Time) {
	if now.After(b.last) {
		full := b.tokens + now.Sub(b.last).Seconds()*b.Rate
		b.tokens = math.Min(b.Burst, full)
		b.spilled += full - b.tokens
		b.last = now
	}
}

// setLimits changes the limits when the client's tier has changed.
func (b *TokenBucket) setLimits(l Limits, now time.Time) {
	if b.Limits != l {
		b.refill(now)
		b.Limits = l
		b.tokens = math.Min(b.tokens, l.Burst)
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

// maxDebtBursts bounds the debt of a bucket, and with it how long a client
// can be refused for what other instances admitted: 10 bursts is enough for
// the start on a fleet of 11 instances that all give a full burst at once.
const maxDebtBursts = 10

// Drain removes n tokens (what other instances admitted since the last
// Drain), allowing debt. Tokens that came in since then and did not fit in,
// because this bucket was full, are set against n first: the others admitted
// their requests while the tokens came in, not all at the end. Without that,
// a client below its limit would be refused for minutes after a long gap
// between two syncs, when the others have admitted thousands of requests.
// Over a longer time all instances together still give out no more than one
// bucket would. But it is not known when in the gap the others admitted their
// requests, so after a gap a recent burst there may not count here: keep the
// gaps short with StartSyncLoop.
func (b *TokenBucket) Drain(now time.Time, n float64) {
	b.refill(now)
	left := math.Min(b.tokens, b.tokens-n+b.spilled) // draining never adds
	b.tokens = math.Max(left, -maxDebtBursts*b.Burst)
	b.spilled = 0
}

// settle starts a new period for Drain when the others admitted nothing.
func (b *TokenBucket) settle(now time.Time) {
	b.refill(now)
	b.spilled = 0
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
	// MaxClients bounds memory: at the limit a new client takes the place of
	// buckets that have refilled (a full bucket carries no information), or
	// of the fullest one found.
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
	return bucketFor(l.buckets, l.MaxClients, client, l.limitsFor(tier), now)
}

// evictSample is how many buckets a new client looks at when the map is
// full. Looking at all of them would hold the lock for milliseconds.
const evictSample = 32

// bucketFor returns the client's bucket with limits lim, and makes one (and
// room for it) if there is none.
func bucketFor(buckets map[string]*TokenBucket, max int, client string, lim Limits, now time.Time) *TokenBucket {
	if b := buckets[client]; b != nil {
		b.setLimits(lim, now)
		return b
	}
	if max > 0 && len(buckets) >= max {
		// Go starts a walk over a map at a random place, so this is a sample.
		seen, dropped, fullest, most := 0, false, "", math.Inf(-1)
		for k, old := range buckets {
			if old.full(now) {
				delete(buckets, k)
				dropped = true
			} else if share := old.tokens / old.Burst; share > most {
				fullest, most = k, share
			}
			if seen++; seen == evictSample {
				break
			}
		}
		if !dropped {
			delete(buckets, fullest) // it loses the least
		}
	}
	b := NewTokenBucket(lim, now)
	buckets[client] = b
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
// Redis hash per client updated with HINCRBYFLOAT every sync interval, with
// an EXPIRE on the key.
type SyncStore struct {
	// IdleAfter is how long a client that sends nothing is remembered (up to
	// twice this). It must be longer than an empty bucket needs to refill.
	IdleAfter time.Duration
	// MaxClients bounds memory: past it, new clients are not counted, so
	// each instance limits them with its own bucket alone.
	MaxClients int

	mu        sync.Mutex
	counts    map[string]map[string]float64 // client -> instance -> admitted
	active    map[string]bool               // clients counted since lastSweep
	lastSweep time.Time
	down      bool
	Calls     int // exchanges served, to show how cheap periodic sync is
}

// NewSyncStore creates an empty store.
func NewSyncStore() *SyncStore {
	return &SyncStore{IdleAfter: 10 * time.Minute, MaxClients: 1_000_000,
		counts: map[string]map[string]float64{}, active: map[string]bool{}}
}

// Clients returns how many clients the store remembers.
func (s *SyncStore) Clients() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return len(s.counts)
}

// expire forgets, once per IdleAfter, the clients that nobody counted since
// the last time (EXPIRE in Redis).
func (s *SyncStore) expire(now time.Time) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.lastSweep.IsZero() {
		s.lastSweep = now
	}
	if s.IdleAfter <= 0 || now.Sub(s.lastSweep) < s.IdleAfter {
		return
	}
	for c := range s.counts {
		if !s.active[c] {
			delete(s.counts, c)
		}
	}
	s.active, s.lastSweep = map[string]bool{}, now
}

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
			if s.MaxClients > 0 && len(s.counts) >= s.MaxClients {
				continue
			}
			m = map[string]float64{}
			s.counts[c] = m
		}
		m[instance] += d
		s.active[c] = true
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
// overshoot by at most what it admits in one interval. The first sync after
// a client has appeared on an instance only notes the others' totals: the
// store does not know how old they are. So a client that is new to every
// instance can use one burst on each.
type SyncedLimiter struct {
	Local    *LocalLimiter
	Store    *SyncStore
	Instance string
	Interval time.Duration

	syncMu     sync.Mutex // one sync at a time: a late answer must not undo a newer one
	mu         sync.Mutex // guards the fields below
	pending    map[string]float64
	lastOthers map[string]float64
	lastSync   time.Time // last try
	SyncErrors int       // read it with StoreErrors while requests run
}

// NewSyncedLimiter creates one instance's limiter.
func NewSyncedLimiter(instance string, def Limits, store *SyncStore, interval time.Duration) *SyncedLimiter {
	return &SyncedLimiter{Local: NewLocalLimiter(def), Store: store, Instance: instance, Interval: interval,
		pending: map[string]float64{}, lastOthers: map[string]float64{}}
}

// Allow decides locally and remembers the admission for the next sync.
// It also syncs when the interval has passed, so a gateway with no
// background goroutine still converges, if more loosely (see StartSyncLoop).
func (s *SyncedLimiter) Allow(client, tier string, now time.Time) Decision {
	s.syncIfDue(now)
	d := s.Local.Allow(client, tier, now)
	if d.Allowed {
		s.mu.Lock()
		s.pending[client]++
		s.mu.Unlock()
	}
	return d
}

// syncIfDue syncs if the interval has passed and nobody else is doing it.
func (s *SyncedLimiter) syncIfDue(now time.Time) {
	if s.due(now) && s.syncMu.TryLock() {
		if s.due(now) { // another request may have synced since the first look
			s.sync(now)
		}
		s.syncMu.Unlock()
	}
}

// StartSyncLoop syncs every Interval on the wall clock, also while no
// request comes, until the returned stop function is called. Without it an
// instance that was quiet reports and learns late: a client that pauses and
// then sends a burst to one instance after the other can get a full burst
// from each.
func (s *SyncedLimiter) StartSyncLoop() (stop func()) {
	if s.Interval <= 0 {
		return func() {}
	}
	done := make(chan struct{})
	var once sync.Once
	go func() {
		t := time.NewTicker(s.Interval)
		defer t.Stop()
		for {
			select {
			case <-done:
				return
			case <-t.C:
				s.syncIfDue(time.Now())
			}
		}
	}()
	return func() { once.Do(func() { close(done) }) }
}

func (s *SyncedLimiter) due(now time.Time) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.Interval > 0 && !now.Before(s.lastSync.Add(s.Interval))
}

// StoreErrors returns how many exchanges with the store failed.
func (s *SyncedLimiter) StoreErrors() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.SyncErrors
}

// Sync exchanges counts with the store. If the store is down the counts
// are kept for the next try (as far as they still matter, see dropRefilled)
// and the limiter runs on local buckets alone
// (fail open: accuracy degrades to N times the limit, but nobody is
// wrongly refused because of an outage of the limiter itself).
func (s *SyncedLimiter) Sync(now time.Time) {
	s.syncMu.Lock()
	defer s.syncMu.Unlock()
	s.sync(now)
}

// sync does the work of Sync; callers hold s.syncMu.
func (s *SyncedLimiter) sync(now time.Time) {
	s.mu.Lock()
	s.lastSync = now
	deltas := s.pending
	s.pending = map[string]float64{}
	s.mu.Unlock()

	s.Local.mu.Lock()
	clients := make([]string, 0, len(s.Local.buckets))
	for c := range s.Local.buckets {
		clients = append(clients, c)
	}
	s.Local.mu.Unlock()

	s.Store.expire(now)
	others, err := s.Store.Exchange(s.Instance, deltas, clients)
	if err != nil {
		s.dropRefilled(deltas, now)
		s.mu.Lock()
		for c, d := range deltas {
			s.pending[c] += d
		}
		s.SyncErrors++
		s.mu.Unlock()
		return
	}
	s.mu.Lock()
	drains := make(map[string]float64, len(clients))
	last := make(map[string]float64, len(clients)) // only clients that still have a bucket
	for _, c := range clients {
		prev, seen := s.lastOthers[c]
		last[c] = others[c]
		if others[c] < prev { // the store forgot the client or lost its data: it counts from 0 again
			prev = 0
		}
		if seen {
			drains[c] = others[c] - prev
		}
	}
	s.lastOthers = last
	s.mu.Unlock()
	s.Local.mu.Lock()
	for _, c := range clients {
		if b := s.Local.buckets[c]; b == nil {
			continue
		} else if d := drains[c]; d > 0 {
			b.Drain(now, d)
		} else {
			b.settle(now)
		}
	}
	s.Local.mu.Unlock()
}

// dropRefilled shortens the counts that the store could not take. What a
// client got here early in an outage has been refilled since, so only what is
// still missing from its bucket is worth telling the others later. It also
// keeps the counts from growing with every client that ever called. Only a
// failed exchange may do this: a count that is merely late (no request came
// for a while) must be reported in full, or a client that sends a burst to
// every instance every few seconds would never be seen by the others.
func (s *SyncedLimiter) dropRefilled(counts map[string]float64, now time.Time) {
	s.Local.mu.Lock()
	defer s.Local.mu.Unlock()
	for c, n := range counts {
		b := s.Local.buckets[c]
		if b == nil || b.full(now) {
			delete(counts, c)
			continue
		}
		counts[c] = math.Min(n, math.Ceil(b.Burst-b.tokens))
	}
}

// CentralStore is one token bucket per client in a shared service. Every
// Take is a network round trip in production.
type CentralStore struct {
	// MaxClients bounds memory, as in LocalLimiter (an EXPIRE in Redis).
	MaxClients int

	mu      sync.Mutex
	buckets map[string]*TokenBucket
	down    bool
	Calls   int
}

// NewCentralStore creates an empty store.
func NewCentralStore() *CentralStore {
	return &CentralStore{MaxClients: 1_000_000, buckets: map[string]*TokenBucket{}}
}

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
	return bucketFor(c.buckets, c.MaxClients, client, l, now).Take(now), nil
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
	Fallbacks int // read it with StoreErrors while requests run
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
		share := func(l Limits) Limits { return Limits{Rate: l.Rate / n, Burst: math.Max(1, l.Burst/n)} }
		c.fallback = NewLocalLimiter(share(c.Default))
		c.fallback.Tiers = make(map[string]Limits, len(c.Tiers))
		for tier, l := range c.Tiers {
			c.fallback.Tiers[tier] = share(l)
		}
	})
	c.mu.Lock()
	c.Fallbacks++
	c.mu.Unlock()
	return c.fallback.Allow(client, tier, now)
}

// StoreErrors returns how many decisions the store could not make.
func (c *CentralLimiter) StoreErrors() int {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.Fallbacks
}
