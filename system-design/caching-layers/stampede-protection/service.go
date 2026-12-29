// The HTTP service of the lesson: a read API in front of a slow database,
// with a shared sharded cache, a lease service, and several app instances
// in one process (each with its own singleflight table), so a stampede and
// every protection can be shown with curl.
//
//	GET  /items/{key}?mode=none|singleflight|lease|xfetch|stale|all[&instance=N]
//	GET  /metrics   Prometheus text: requests by result, recomputes, waiters, leases, DB load
//	GET  /health
//	POST /admin/expire?key=K     end K's soft TTL now
//	POST /admin/flush            empty the whole cache
//	POST /admin/write?key=K      change K in the database and invalidate it (fences old recomputes)
//	POST /admin/db?latency_ms=200&fail=false
//	POST /admin/lock?latency_ms=0&timeout_ms=500
//
// The /admin routes have no login: they exist to play with the lesson, so
// keep the service on loopback.
//
// Author: Animesh Kumar Dubey

package stampede

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"net/url"
	"strconv"
	"sync"
	"sync/atomic"
	"time"
)

// ServiceConfig configures NewService. Zero values get the defaults shown.
type ServiceConfig struct {
	Instances   int           // app instances in this process (4)
	Shards      int           // cache shards (4)
	TTL         time.Duration // soft TTL of every mode (30 s)
	DBLatency   time.Duration // cost of one recompute (200 ms)
	DB          *DB           // the database (a new one with DBLatency)
	LeaseTTL    time.Duration // lease expiry (1 s, at least 2 x DBLatency)
	LeaseRetry  time.Duration // poll interval while another instance recomputes (10 ms)
	LockLatency time.Duration // round trip to the lease service (0)
	LockTimeout time.Duration // give up on a lease call after this and recompute anyway (500 ms; negative: wait)
	LoadTimeout time.Duration // bound on one recompute, leases and polling included (5 s, more for a slow database)
	Clock       Clock         // TTLs and leases (wall clock)
	Logger      *slog.Logger  // one JSON line per request (discard)
	Seed        uint64        // XFetch and jitter random sources (1)
}

const (
	// maxKeyLen and maxRequestIDLen bound what a client can make the
	// service keep in memory and in its log.
	maxKeyLen       = 256
	maxRequestIDLen = 128
	// maxAdminMs bounds the latencies and timeouts of the /admin routes.
	maxAdminMs = 60_000
	// sweepEvery is how often the cache drops what nobody asks for again.
	sweepEvery = 10 * time.Second
)

// Item is the answer of GET /items/{key}.
type Item struct {
	Key      string  `json:"key"`
	Value    string  `json:"value"`
	Version  int64   `json:"version"`
	Source   string  `json:"source"` // hit, stale, joined, recomputed, lease_waited, stale_if_error
	Mode     string  `json:"mode"`
	Instance int     `json:"instance"`
	AgeMs    float64 `json:"age_ms"`
}

// Service is the HTTP service.
type Service struct {
	cfg       ServiceConfig
	clock     Clock
	logger    *slog.Logger
	store     *Store
	leases    *LeaseService
	lock      *LockClient
	db        *DB
	instances []*Instance
	policies  map[string]*Policy // a Policy never changes: flights keep a pointer to theirs
	polMu     sync.RWMutex
	swept     atomic.Int64 // when the last sweep of the cache started (clock time, ns)

	rr, ids     atomic.Uint64
	leaseWaits  atomic.Int64 // requests (leaders) polling for another instance's recompute now
	inflightDB  atomic.Int64
	background  sync.WaitGroup
	reg         *Registry
	httpReqs    *CounterVec
	httpLatency *Histogram
	results     *CounterVec
	recomputes  *CounterVec
	duplicates  *CounterVec
	failOpen    *CounterVec
	waitersTot  *CounterVec
	writes      *CounterVec
	dbQueries   *CounterVec
	dbLatency   *Histogram
}

// NewService builds the service.
func NewService(cfg ServiceConfig) (*Service, error) {
	if cfg.Instances <= 0 {
		cfg.Instances = 4
	}
	if cfg.Shards <= 0 {
		cfg.Shards = 4
	}
	if cfg.TTL <= 0 {
		cfg.TTL = 30 * time.Second
	}
	if cfg.DBLatency <= 0 {
		cfg.DBLatency = 200 * time.Millisecond
	}
	if cfg.DB == nil {
		cfg.DB = NewDB(cfg.DBLatency)
	}
	if cfg.LeaseTTL <= 0 {
		cfg.LeaseTTL = max(time.Second, 2*cfg.DBLatency)
	}
	if cfg.LeaseRetry <= 0 {
		cfg.LeaseRetry = 10 * time.Millisecond
	}
	if cfg.LockTimeout == 0 { // must end well before LoadTimeout, or a dead lease service stops reads
		cfg.LockTimeout = 500 * time.Millisecond
	}
	if cfg.LoadTimeout <= 0 { // room for a full lease wait and then a load without a lease
		cfg.LoadTimeout = max(5*time.Second, 2*cfg.LeaseTTL+2*cfg.DBLatency)
	}
	if cfg.Logger == nil {
		cfg.Logger = slog.New(slog.NewJSONHandler(io.Discard, nil))
	}
	if cfg.Seed == 0 {
		cfg.Seed = 1
	}
	s := &Service{cfg: cfg, clock: clockOrReal(cfg.Clock), logger: cfg.Logger, store: NewStore(cfg.Shards),
		leases: NewLeaseService(), db: cfg.DB, policies: map[string]*Policy{}}
	s.swept.Store(s.clock.Now().UnixNano())
	s.lock = NewLockClient(s.leases, s.clock)
	s.lock.SetLatency(cfg.LockLatency)
	for i := 0; i < cfg.Instances; i++ {
		s.instances = append(s.instances, NewInstance(fmt.Sprintf("app-%d", i), s.store, cfg.Seed+uint64(i)))
	}
	for _, m := range Modes {
		p := MustPolicy(m, cfg.TTL)
		p.LeaseTTL, p.LeaseRetry, p.LockTimeout = cfg.LeaseTTL, cfg.LeaseRetry, cfg.LockTimeout
		p.LeaseMaxWait = 2 * cfg.LeaseTTL
		s.policies[m] = &p
	}
	s.initMetrics()
	return s, nil
}

func (s *Service) initMetrics() {
	r := NewRegistry()
	s.reg = r
	s.httpReqs = r.NewCounterVec("http_requests_total", "HTTP requests by route and status code.", "route", "code")
	s.httpLatency = r.NewHistogram("http_request_duration_seconds", "Latency of GET /items as the client sees it.", nil)
	s.results = r.NewCounterVec("cache_requests_total", "Item requests by mode and how they were answered.", "mode", "result")
	s.recomputes = r.NewCounterVec("cache_recomputes_total", "Database loads (recomputes) that returned a value, by mode and why they ran.", "mode", "reason")
	s.duplicates = r.NewCounterVec("cache_duplicate_recomputes_total", "Recomputes that ended after another one had already stored a value for the key.", "mode")
	s.failOpen = r.NewCounterVec("cache_fail_open_total", "Recomputes started without a lease (lock timeout or lease wait exhausted).", "mode")
	s.waitersTot = r.NewCounterVec("cache_waiters_total", "Requests that waited for a recompute: on this instance's flight or on another instance's lease.", "kind")
	s.writes = r.NewCounterVec("cache_store_writes_total", "Writes to the shared cache by result (stored, fenced, older_version).", "result")
	s.dbQueries = r.NewCounterVec("db_queries_total", "Database reads by result.", "result")
	s.dbLatency = r.NewHistogram("db_query_duration_seconds", "Duration of one database read.", nil)
	r.NewGaugeFunc("cache_waiters", "Requests waiting for a recompute right now.", []string{"kind"}, func() map[string]float64 {
		n := 0
		for _, in := range s.instances {
			n += in.Waiting()
		}
		return map[string]float64{JoinLabelValues("singleflight"): float64(n), JoinLabelValues("lease"): float64(s.leaseWaits.Load())}
	})
	r.NewGaugeFunc("cache_flights_inflight", "Recomputes in progress, per app instance.", []string{"instance"}, func() map[string]float64 {
		out := map[string]float64{}
		for _, in := range s.instances {
			out[JoinLabelValues(in.ID)] = float64(in.Flights())
		}
		return out
	})
	r.NewGaugeFunc("cache_entries", "Entries in each cache shard.", []string{"shard"}, func() map[string]float64 {
		out := map[string]float64{}
		for _, st := range s.store.Shards() {
			out[JoinLabelValues(st.Name)] = float64(st.Entries)
		}
		return out
	})
	r.NewCounterFunc("cache_shard_ops_total", "Reads and writes per cache shard (hot-key skew shows here).", []string{"shard", "op"}, func() map[string]float64 {
		out := map[string]float64{}
		for _, st := range s.store.Shards() {
			out[JoinLabelValues(st.Name, "read")] = float64(st.Reads)
			out[JoinLabelValues(st.Name, "write")] = float64(st.Writes)
		}
		return out
	})
	r.NewCounterFunc("lease_requests_total", "Lease service calls by result.", []string{"result"}, func() map[string]float64 {
		out := map[string]float64{}
		for k, v := range s.leases.Counts() {
			out[JoinLabelValues(k)] = float64(v)
		}
		out[JoinLabelValues("client_timeout")] = float64(s.lock.Timeouts())
		out[JoinLabelValues("late_grant_released")] = float64(s.lock.LateReleased())
		return out
	})
	r.NewGaugeFunc("db_inflight", "Database reads in progress.", nil, func() map[string]float64 {
		return map[string]float64{"": float64(s.inflightDB.Load())}
	})
}

// Registry returns the metrics registry.
func (s *Service) Registry() *Registry { return s.reg }

// DB returns the database.
func (s *Service) DB() *DB { return s.db }

// Store returns the shared cache.
func (s *Service) Store() *Store { return s.store }

// Leases returns the lease service.
func (s *Service) Leases() *LeaseService { return s.leases }

// Lock returns the lease client (to make the lock service slow).
func (s *Service) Lock() *LockClient { return s.lock }

// Instances returns the app instances.
func (s *Service) Instances() []*Instance { return s.instances }

// LoadTimeout returns the bound on one recompute, and so on one answer.
func (s *Service) LoadTimeout() time.Duration { return s.cfg.LoadTimeout }

// SetLockTimeout changes the lease call timeout of every mode (0 or less:
// wait). Requests that are running read their policy without a lock, so
// they keep the old one; new requests get a changed copy.
func (s *Service) SetLockTimeout(d time.Duration) {
	s.polMu.Lock()
	defer s.polMu.Unlock()
	for m, p := range s.policies {
		c := *p
		c.LockTimeout = d
		s.policies[m] = &c
	}
}

func (s *Service) policy(mode string) (*Policy, bool) {
	s.polMu.RLock()
	defer s.polMu.RUnlock()
	p, ok := s.policies[mode]
	return p, ok
}

// Close waits for background work (refreshes, lease releases, sweeps).
func (s *Service) Close() { s.background.Wait() }

func (s *Service) inBackground(f func()) {
	s.background.Add(1)
	go func() {
		defer s.background.Done()
		f()
	}()
}

// sweep cleans the cache in the background if the last time was at least
// sweepEvery ago. The guards against old writes stay several times longer
// than any recompute may take.
func (s *Service) sweep(now time.Time) {
	last := s.swept.Load()
	if now.UnixNano()-last < int64(sweepEvery) || !s.swept.CompareAndSwap(last, now.UnixNano()) {
		return
	}
	s.inBackground(func() { s.store.Sweep(now, max(time.Minute, 4*s.cfg.LoadTimeout)) })
}

// release gives a lease back. Over a slow network that takes a while, and
// nobody has to wait for it: the value is stored already.
func (s *Service) release(key string, token uint64) {
	switch {
	case token == 0:
	case s.lock.Latency() == 0:
		s.lock.Release(key, token)
	default:
		s.inBackground(func() { s.lock.Release(key, token) })
	}
}

// Get answers one request for key under mode on instance i (-1: round robin).
func (s *Service) Get(ctx context.Context, mode, key string, i int) (Item, error) {
	p, ok := s.policy(mode)
	if !ok {
		return Item{}, fmt.Errorf("unknown mode %q", mode)
	}
	if i < 0 || i >= len(s.instances) {
		i = int(s.rr.Add(1)-1) % len(s.instances)
	}
	in := s.instances[i]
	now := s.clock.Now()
	s.sweep(now)
	d := in.Lookup(p, key, now)
	item := func(e Entry, source string) Item {
		return Item{Key: key, Value: e.Value, Version: e.Version, Source: source, Mode: mode, Instance: i,
			AgeMs: float64(s.clock.Now().Sub(e.WrittenAt).Microseconds()) / 1000}
	}
	switch d.Action {
	case ActHit, ActStale:
		if d.Refresh != nil {
			s.startBackground(in, d.Refresh, d.Next)
		}
		src := "hit"
		if d.Action == ActStale {
			src = "stale"
		}
		s.results.Inc(mode, src)
		return item(d.Entry, src), nil
	case ActJoin:
		s.waitersTot.Inc("singleflight")
		select {
		case <-d.Flight.Done():
		case <-ctx.Done():
			in.Leave(d.Flight)
			s.results.Inc(mode, "error")
			return Item{}, ctx.Err()
		}
		e, err := d.Flight.Result()
		if err != nil {
			return s.staleIfError(mode, key, i, err)
		}
		s.results.Inc(mode, "joined")
		return item(e, "joined"), nil
	}
	// This request leads the recompute. It runs detached from the client's
	// cancellation: if this client goes away, the requests that joined the
	// flight still need the value.
	lctx, cancel := context.WithTimeout(context.WithoutCancel(ctx), s.cfg.LoadTimeout)
	defer cancel()
	e, err := s.lead(lctx, in, d.Flight, d.Action)
	if err != nil {
		return s.staleIfError(mode, key, i, err)
	}
	src := "recomputed"
	if !d.Flight.Loaded {
		src = "lease_waited"
	}
	s.results.Inc(mode, src)
	return item(e, src), nil
}

// staleIfError answers from an expired entry that is still in the store
// when the recompute failed (RFC 5861 stale-if-error), or returns err. If
// it was an early recompute (XFetch) that failed, the entry is still fresh
// and the answer is an ordinary hit.
func (s *Service) staleIfError(mode, key string, i int, err error) (Item, error) {
	now := s.clock.Now()
	if e, ok := s.store.Get(key, now); ok {
		src := "stale_if_error"
		if e.Fresh(now) {
			src = "hit"
		}
		s.results.Inc(mode, src)
		return Item{Key: key, Value: e.Value, Version: e.Version, Source: src, Mode: mode, Instance: i,
			AgeMs: float64(s.clock.Now().Sub(e.WrittenAt).Microseconds()) / 1000}, nil
	}
	s.results.Inc(mode, "error")
	return Item{}, err
}

func (s *Service) startBackground(in *Instance, f *Flight, next Action) {
	s.inBackground(func() {
		ctx, cancel := context.WithTimeout(context.Background(), s.cfg.LoadTimeout)
		defer cancel()
		_, _ = s.lead(ctx, in, f, next)
	})
}

// lead drives a flight from act until it has a value or fails.
func (s *Service) lead(ctx context.Context, in *Instance, f *Flight, act Action) (Entry, error) {
	p := f.Policy
	polling := false
	defer func() {
		if polling {
			s.leaseWaits.Add(-1)
		}
	}()
	for {
		switch act {
		case ActLoad:
			if polling {
				s.leaseWaits.Add(-1)
				polling = false
			}
			if f.FailOpen { // counted at the start: a load that fails had no lease either
				s.failOpen.Inc(p.Name)
			}
			s.inflightDB.Add(1)
			t := time.Now()
			val, ver, err := s.db.Read(ctx, f.Key)
			s.dbLatency.Observe(time.Since(t).Seconds())
			s.inflightDB.Add(-1)
			if err != nil {
				s.dbQueries.Inc("error")
				s.release(f.Key, in.Fail(f, err))
				return Entry{}, err
			}
			s.dbQueries.Inc("ok")
			res := in.Finish(f, val, ver, s.clock.Now())
			s.recomputes.Inc(p.Name, f.Reason)
			if res.Duplicate {
				s.duplicates.Inc(p.Name)
			}
			s.writes.Inc(string(res.Write))
			s.release(f.Key, res.Release)
			return res.Entry, nil
		case ActLease:
			lctx, cancel := ctx, context.CancelFunc(func() {})
			if p.LockTimeout > 0 {
				lctx, cancel = context.WithTimeout(ctx, p.LockTimeout)
			}
			r, err := s.lock.Acquire(lctx, f.Key, in.ID, p.LeaseTTL)
			cancel()
			var d Decision
			if err != nil && ctx.Err() != nil { // no time left for a database read either
				s.release(f.Key, in.Fail(f, ctx.Err()))
				return Entry{}, ctx.Err()
			}
			if err != nil {
				d = in.OnLeaseTimeout(f, s.clock.Now())
			} else {
				d = in.OnLeaseReply(f, r, s.clock.Now())
			}
			if d.Action == ActHit { // the previous holder stored the value just before our grant
				s.release(f.Key, d.Token)
				return d.Entry, nil
			}
			act = d.Action
		case ActRetry:
			if !polling && !f.Background { // a request now waits for another instance's recompute
				polling = true
				s.leaseWaits.Add(1)
				s.waitersTot.Inc("lease")
			}
			t := time.NewTimer(p.LeaseRetry)
			select {
			case <-t.C:
			case <-ctx.Done():
				t.Stop()
				s.release(f.Key, in.Fail(f, ctx.Err()))
				return Entry{}, ctx.Err()
			}
			d := in.Retry(f, s.clock.Now())
			if d.Action == ActHit {
				return d.Entry, nil
			}
			act = d.Action
		default: // the flight ended elsewhere; wait for its result
			select {
			case <-f.Done():
				return f.Result()
			case <-ctx.Done():
				return Entry{}, ctx.Err()
			}
		}
	}
}

// Write changes key in the database and invalidates the cache: the entry
// is deleted, any lease on it is dropped and the key's fence is raised, so
// a recompute that read the old row cannot store it.
func (s *Service) Write(key string) int64 {
	v := s.db.Write(key)
	tok := s.leases.Invalidate(key, s.clock.Now())
	s.store.Invalidate(key, v, tok)
	return v
}

type requestIDKey struct{}

// Handler returns the HTTP handler.
func (s *Service) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /items/{key}", s.handleItem)
	mux.HandleFunc("GET /health", func(w http.ResponseWriter, r *http.Request) {
		s.httpReqs.Inc("/health", "200")
		fmt.Fprintln(w, "ok")
	})
	mux.HandleFunc("GET /metrics", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/plain; version=0.0.4")
		s.reg.WritePrometheus(w)
	})
	mux.HandleFunc("POST /admin/expire", func(w http.ResponseWriter, r *http.Request) {
		key := r.URL.Query().Get("key")
		if !s.store.Expire(key, s.clock.Now()) {
			s.admin(w, http.StatusNotFound, "key %q is not cached", key)
			return
		}
		s.admin(w, http.StatusOK, "soft TTL of %q ended", key)
	})
	mux.HandleFunc("POST /admin/flush", func(w http.ResponseWriter, r *http.Request) {
		s.admin(w, http.StatusOK, "flushed %d entries", s.store.Flush())
	})
	mux.HandleFunc("POST /admin/write", func(w http.ResponseWriter, r *http.Request) {
		key := r.URL.Query().Get("key")
		if key == "" || len(key) > maxKeyLen {
			s.admin(w, http.StatusBadRequest, "key is required (at most %d bytes)", maxKeyLen)
			return
		}
		s.admin(w, http.StatusOK, "%q is now version %d in the database; cache entry invalidated", key, s.Write(key))
	})
	mux.HandleFunc("POST /admin/db", func(w http.ResponseWriter, r *http.Request) {
		// Check every parameter before changing anything, so that a 400
		// means that nothing happened.
		q := r.URL.Query()
		latency, err := adminMs(q, "latency_ms")
		if err != nil {
			s.admin(w, http.StatusBadRequest, "%v", err)
			return
		}
		fail, failErr := strconv.ParseBool(q.Get("fail"))
		if q.Get("fail") != "" && failErr != nil {
			s.admin(w, http.StatusBadRequest, "fail must be true or false")
			return
		}
		if latency >= 0 {
			s.db.SetLatency(latency)
		}
		if q.Get("fail") != "" {
			s.db.SetFailing(fail)
		}
		s.admin(w, http.StatusOK, "database updated")
	})
	mux.HandleFunc("POST /admin/lock", func(w http.ResponseWriter, r *http.Request) {
		q := r.URL.Query()
		latency, err := adminMs(q, "latency_ms")
		timeout, err2 := adminMs(q, "timeout_ms")
		if err := errors.Join(err, err2); err != nil {
			s.admin(w, http.StatusBadRequest, "%v", err)
			return
		}
		if latency >= 0 {
			s.lock.SetLatency(latency)
		}
		if timeout >= 0 {
			s.SetLockTimeout(timeout)
		}
		s.admin(w, http.StatusOK, "lock service updated")
	})
	return mux
}

// adminMs reads a number of milliseconds from the query (-1: not given).
func adminMs(q url.Values, name string) (time.Duration, error) {
	v := q.Get(name)
	if v == "" {
		return -1, nil
	}
	ms, err := strconv.Atoi(v)
	if err != nil || ms < 0 || ms > maxAdminMs {
		return -1, fmt.Errorf("%s must be a whole number from 0 to %d", name, maxAdminMs)
	}
	return time.Duration(ms) * time.Millisecond, nil
}

func (s *Service) admin(w http.ResponseWriter, code int, format string, args ...any) {
	s.httpReqs.Inc("/admin", strconv.Itoa(code))
	w.WriteHeader(code)
	fmt.Fprintf(w, format+"\n", args...)
}

func (s *Service) handleItem(w http.ResponseWriter, r *http.Request) {
	start := time.Now()
	id := r.Header.Get("X-Request-Id")
	if id == "" || len(id) > maxRequestIDLen {
		id = fmt.Sprintf("sp-%08d", s.ids.Add(1))
	}
	w.Header().Set("X-Request-Id", id)
	ctx := context.WithValue(r.Context(), requestIDKey{}, id)
	key, mode := r.PathValue("key"), r.URL.Query().Get("mode")
	if mode == "" {
		mode = ModeAll
	}
	if len(key) > maxKeyLen {
		s.reply(w, start, id, "", "", http.StatusBadRequest, map[string]string{"error": fmt.Sprintf("the key must have at most %d bytes", maxKeyLen)}, "")
		return
	}
	inst := -1
	if v := r.URL.Query().Get("instance"); v != "" {
		n, err := strconv.Atoi(v)
		if err != nil || n < 0 || n >= len(s.instances) {
			s.reply(w, start, id, mode, key, http.StatusBadRequest, map[string]string{"error": fmt.Sprintf("instance must be 0..%d", len(s.instances)-1)}, "")
			return
		}
		inst = n
	}
	if _, ok := s.policy(mode); !ok {
		s.reply(w, start, id, mode, key, http.StatusBadRequest, map[string]string{"error": fmt.Sprintf("mode must be one of %v", Modes)}, "")
		return
	}
	it, err := s.Get(ctx, mode, key, inst)
	if err != nil {
		code := http.StatusServiceUnavailable
		if errors.Is(err, context.Canceled) {
			code = 499 // client closed the request (nginx's code)
		}
		s.reply(w, start, id, mode, key, code, map[string]string{"error": err.Error()}, "error")
		return
	}
	w.Header().Set("X-Cache", it.Source)
	w.Header().Set("X-Instance", strconv.Itoa(it.Instance))
	s.reply(w, start, id, mode, key, http.StatusOK, it, it.Source)
}

func (s *Service) reply(w http.ResponseWriter, start time.Time, id, mode, key string, code int, body any, source string) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(body)
	el := time.Since(start)
	s.httpReqs.Inc("/items/{key}", strconv.Itoa(code))
	s.httpLatency.Observe(el.Seconds())
	s.logger.Info("request", "request_id", id, "route", "/items/{key}", "mode", mode, "key", key, "status", code,
		"source", source, "duration_ms", float64(el.Microseconds())/1000)
}
