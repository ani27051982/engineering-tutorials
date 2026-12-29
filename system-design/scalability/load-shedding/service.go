// The HTTP service of the lesson: a small shop API that protects itself
// from overload. Every request is classified (route -> class and cost),
// tagged with its tenant, shard and propagated deadline, and goes through
// the shard's Limiter before any work starts. A shed request gets a fast
// 503 with Retry-After and X-Shed-Reason. GET /health (liveness) stays 200
// while the server sheds; GET /ready (readiness) turns 503 so a load
// balancer sends less traffic. GET /metrics is Prometheus text.
//
// Author: Animesh Kumar Dubey

package shedding

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"hash/fnv"
	"io"
	"log/slog"
	"math"
	"net/http"
	"os"
	"strconv"
	"sync/atomic"
	"time"
)

// Header names. The deadline is relative (milliseconds left when the caller
// sent the request), like gRPC's grpc-timeout, so clock skew between hosts
// does not matter; each hop subtracts the time it spent.
const (
	HeaderDeadline   = "X-Deadline-Ms"
	HeaderTenant     = "X-Tenant"
	HeaderAttempt    = "X-Retry-Attempt"
	HeaderRequestID  = "X-Request-Id"
	HeaderShedReason = "X-Shed-Reason"
	HeaderIdemKey    = "Idempotency-Key"
)

// Limits on what a caller may send. Keys and tenants of checkouts are kept
// with the order, so their length is part of the memory the node needs.
const (
	maxBody       = 64 << 10
	maxNameLen    = 200 // Idempotency-Key and X-Tenant of a checkout
	maxRequestID  = 128
	maxDeadlineMs = 3_600_000 // one hour
)

// Route describes one endpoint: its priority class and its cost.
type Route struct {
	Name  string
	Class Class
	Cost  float64
}

// Routes of the shop API. Search is the expensive one.
var Routes = map[string]Route{
	"checkout": {"checkout", Critical, 2},
	"browse":   {"browse", Normal, 1},
	"search":   {"search", Normal, 6},
	"prefetch": {"prefetch", Background, 1},
}

// RouteNames lists the routes in a stable order.
var RouteNames = []string{"checkout", "browse", "search", "prefetch"}

// ServiceConfig configures NewService.
type ServiceConfig struct {
	// Shed is the admission config (see Preset); Shed.CostUnit is the
	// service time of cost 1.
	Shed Config
	// Shards splits items over shards (default 1); PerShard gives each
	// shard its own limiter (workers and queue split evenly).
	Shards   int
	PerShard bool
	// Clock drives queue waits and deadlines (default wall clock).
	Clock Clock
	// Work performs d of simulated work (default: sleep, stops early if ctx ends).
	Work func(ctx context.Context, d time.Duration)
	// Logger gets one JSON line per request (default: discard).
	Logger *slog.Logger
	// Stock is the starting inventory (default: sku-0..sku-99 with 1,000 units).
	Stock map[string]int
	// ReadyThreshold is the shed ratio over the last 2 s at which /ready
	// turns 503 (default 0.05).
	ReadyThreshold float64
	// ReadyMinSamples is the fewest requests in the window before /ready
	// can turn 503 (default 20).
	ReadyMinSamples int
	// BodyTimeout is how long a request's body may take to arrive (default
	// 5 s, wall clock: it guards the connection, not the queue).
	BodyTimeout time.Duration
	// BugShedBetweenWrites re-checks the deadline between the checkout's two
	// writes and sheds there: the bug the lesson demonstrates. Off by default.
	BugShedBetweenWrites bool
}

// ServiceMetrics are the metrics the service records.
type ServiceMetrics struct {
	Registry  *Registry
	Requests  *CounterVec // http_requests_total{route,code}
	Served    *CounterVec // requests_served_total{class}
	Shed      *CounterVec // requests_shed_total{class,reason}
	Partial   *CounterVec // checkout_partial_writes_total{}
	Duration  *Histogram  // request_duration_seconds (served requests)
	QueueWait *Histogram  // queue_wait_seconds
}

// Service is the HTTP service. Build it with NewService.
type Service struct {
	cfg     ServiceConfig
	clock   Clock
	shards  *Sharded
	store   *Store
	ready   *Readiness
	logger  *slog.Logger
	metrics *ServiceMetrics
	seq     atomic.Int64
}

// NewService builds the service.
func NewService(cfg ServiceConfig) (*Service, error) {
	if cfg.Shards < 1 {
		cfg.Shards = 1
	}
	if cfg.Shed.CostUnit <= 0 {
		cfg.Shed.CostUnit = 5 * time.Millisecond
	}
	if cfg.ReadyThreshold <= 0 {
		cfg.ReadyThreshold = 0.05
	}
	if cfg.ReadyMinSamples <= 0 {
		cfg.ReadyMinSamples = 20
	}
	if cfg.BodyTimeout <= 0 {
		cfg.BodyTimeout = 5 * time.Second
	}
	clock := clockOrReal(cfg.Clock)
	if cfg.Work == nil {
		cfg.Work = SleepWork
	}
	if cfg.Logger == nil {
		cfg.Logger = slog.New(slog.NewJSONHandler(io.Discard, nil))
	}
	if cfg.Stock == nil {
		cfg.Stock = map[string]int{}
		for i := 0; i < 100; i++ {
			cfg.Stock[fmt.Sprintf("sku-%d", i)] = 1000
		}
	}
	sh, err := NewSharded(cfg.Shed, cfg.Shards, cfg.PerShard, clock)
	if err != nil {
		return nil, err
	}
	reg := NewRegistry()
	m := &ServiceMetrics{
		Registry:  reg,
		Requests:  reg.NewCounterVec("http_requests_total", "HTTP responses by route and status code.", "route", "code"),
		Served:    reg.NewCounterVec("requests_served_total", "Requests that got a worker and were served, by class.", "class"),
		Shed:      reg.NewCounterVec("requests_shed_total", "Requests shed (503 without doing the work), by class and reason.", "class", "reason"),
		Partial:   reg.NewCounterVec("checkout_partial_writes_total", "Checkouts stopped between their two writes (must stay 0).", "step"),
		Duration:  reg.NewHistogram("request_duration_seconds", "Latency of served requests, queue wait included.", nil),
		QueueWait: reg.NewHistogram("queue_wait_seconds", "Time served requests waited for a worker.", nil),
	}
	s := &Service{cfg: cfg, clock: clock, shards: sh, store: NewStore(cfg.Stock), logger: cfg.Logger, metrics: m,
		ready: NewReadiness(cfg.ReadyThreshold, cfg.ReadyMinSamples, 2*time.Second, 4, clock)}

	shardLabel := func(i int) string {
		if !sh.PerShard() {
			return "all"
		}
		return strconv.Itoa(i)
	}
	reg.NewGaugeFunc("inflight_requests", "Requests being served (holding a worker).", []string{"shard"}, func() map[string]float64 {
		out := map[string]float64{}
		for i, l := range sh.Limiters() {
			out[JoinLabelValues(shardLabel(i))] = float64(l.Snapshot().Busy)
		}
		return out
	})
	reg.NewGaugeFunc("workers", "Requests that may be served at once (inflight_requests / workers is the utilisation).", []string{"shard"}, func() map[string]float64 {
		out := map[string]float64{}
		for i, l := range sh.Limiters() {
			out[JoinLabelValues(shardLabel(i))] = float64(l.Snapshot().Workers)
		}
		return out
	})
	reg.NewGaugeFunc("queued_requests", "Requests waiting for a worker, by class.", []string{"shard", "class"}, func() map[string]float64 {
		out := map[string]float64{}
		for i, l := range sh.Limiters() {
			snap := l.Snapshot()
			for _, c := range Classes {
				out[JoinLabelValues(shardLabel(i), c.String())] = float64(snap.QueuedByClass[c.String()])
			}
		}
		return out
	})
	reg.NewGaugeFunc("standing_queue", "1 while the queue has not been empty for the CoDel interval (overloaded: short queue timeout, LIFO).", []string{"shard"}, func() map[string]float64 {
		out := map[string]float64{}
		for i, l := range sh.Limiters() {
			v := 0.0
			if l.Snapshot().Standing {
				v = 1
			}
			out[JoinLabelValues(shardLabel(i))] = v
		}
		return out
	})
	reg.NewGaugeFunc("ready", "1 if GET /ready answers 200 (the load balancer may send traffic).", nil, func() map[string]float64 {
		v := 0.0
		if s.ready.Ready() {
			v = 1
		}
		return map[string]float64{"": v}
	})
	reg.NewGaugeFunc("shed_ratio", "Share of requests shed over the readiness window.", nil, func() map[string]float64 {
		r, _ := s.ready.ShedRatio()
		return map[string]float64{"": r}
	})
	reg.NewGaugeFunc("checkout_units", "Units reserved and units ordered; they must be equal.", []string{"kind"}, func() map[string]float64 {
		res, ord, _ := s.store.Totals()
		return map[string]float64{JoinLabelValues("reserved"): float64(res), JoinLabelValues("ordered"): float64(ord)}
	})
	return s, nil
}

// SleepWork waits d, or less if ctx ends first.
func SleepWork(ctx context.Context, d time.Duration) {
	if d <= 0 {
		return
	}
	t := time.NewTimer(d)
	defer t.Stop()
	select {
	case <-t.C:
	case <-ctx.Done():
	}
}

// Metrics returns the service's metrics.
func (s *Service) Metrics() *ServiceMetrics { return s.metrics }

// Store returns the checkout store.
func (s *Service) Store() *Store { return s.store }

// Shards returns the limiters.
func (s *Service) Shards() *Sharded { return s.shards }

// Readiness returns the readiness tracker.
func (s *Service) Readiness() *Readiness { return s.ready }

// ShardOf maps a key to its shard (FNV-1a modulo the shard count).
func ShardOf(key string, shards int) int {
	if shards <= 1 {
		return 0
	}
	h := fnv.New32a()
	_, _ = h.Write([]byte(key))
	return int(h.Sum32() % uint32(shards))
}

// Handler returns the HTTP handler.
func (s *Service) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /browse/{item}", func(w http.ResponseWriter, r *http.Request) {
		item := r.PathValue("item")
		s.serve(w, r, Routes["browse"], item, func(ctx context.Context, rec *record) (any, int) {
			s.cfg.Work(ctx, s.cost(Routes["browse"]))
			return map[string]any{"item": item, "price_cents": 100 + ShardOf(item, 1000)}, http.StatusOK
		})
	})
	mux.HandleFunc("GET /search", func(w http.ResponseWriter, r *http.Request) {
		q := r.URL.Query().Get("q")
		s.serve(w, r, Routes["search"], q, func(ctx context.Context, rec *record) (any, int) {
			s.cfg.Work(ctx, s.cost(Routes["search"]))
			return map[string]any{"q": q, "results": []string{"sku-1", "sku-2", "sku-3"}}, http.StatusOK
		})
	})
	mux.HandleFunc("GET /prefetch/{item}", func(w http.ResponseWriter, r *http.Request) {
		item := r.PathValue("item")
		s.serve(w, r, Routes["prefetch"], item, func(ctx context.Context, rec *record) (any, int) {
			s.cfg.Work(ctx, s.cost(Routes["prefetch"]))
			return map[string]any{"item": item, "prefetched": true}, http.StatusOK
		})
	})
	mux.HandleFunc("POST /checkout", s.checkout)
	mux.HandleFunc("GET /health", func(w http.ResponseWriter, _ *http.Request) {
		// Liveness: the process answers. Never tied to overload.
		_, _ = io.WriteString(w, "ok\n")
	})
	mux.HandleFunc("GET /ready", func(w http.ResponseWriter, _ *http.Request) {
		ratio, n := s.ready.ShedRatio()
		if !s.ready.Ready() {
			w.WriteHeader(http.StatusServiceUnavailable)
			fmt.Fprintf(w, "not ready: shed %.1f%% of the last %.0f requests\n", 100*ratio, n)
			return
		}
		fmt.Fprintf(w, "ready: shed %.1f%% of the last %.0f requests\n", 100*ratio, n)
	})
	mux.HandleFunc("GET /stats", func(w http.ResponseWriter, _ *http.Request) {
		var snaps []Snapshot
		for _, l := range s.shards.Limiters() {
			snaps = append(snaps, l.Snapshot())
		}
		res, ord, orders := s.store.Totals()
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(map[string]any{"shards": snaps, "ready": s.ready.Ready(),
			"checkout": map[string]int{"reserved_units": res, "ordered_units": ord, "orders": orders}})
	})
	mux.HandleFunc("GET /metrics", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "text/plain; version=0.0.4")
		s.metrics.Registry.WritePrometheus(w)
	})
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.ContentLength != 0 {
			// A body that never arrives must not hold the connection for
			// ever: no limiter sees a request that is still being read.
			_ = http.NewResponseController(w).SetReadDeadline(time.Now().Add(s.cfg.BodyTimeout))
		}
		mux.ServeHTTP(w, r)
	})
}

func (s *Service) cost(rt Route) time.Duration {
	return time.Duration(rt.Cost * float64(s.cfg.Shed.CostUnit))
}

// record is what one request's log line and metrics need.
type record struct {
	id, route, tenant string
	class             Class
	attempt, shard    int
	start             time.Time // wall clock, for the latency histogram
	deadline          time.Time
}

// newRequest reads the headers into a shedder request.
func (s *Service) newRequest(r *http.Request, rt Route, key string) (*Request, *record) {
	rec := &record{route: rt.Name, start: time.Now(), shard: ShardOf(key, s.cfg.Shards)}
	rec.id = r.Header.Get(HeaderRequestID)
	if rec.id == "" || len(rec.id) > maxRequestID {
		rec.id = fmt.Sprintf("ls-%08d", s.seq.Add(1))
	}
	rec.tenant = r.Header.Get(HeaderTenant)
	if rec.tenant == "" {
		rec.tenant = "anonymous"
	}
	rec.attempt = 1
	if n, err := strconv.Atoi(r.Header.Get(HeaderAttempt)); err == nil && n > 1 {
		rec.attempt = n
	}
	rec.class = ClassForAttempt(rt.Class, rec.attempt)
	now := s.clock.Now()
	// A value that is no number counts as no deadline. The rest is cut to
	// 0..1 hour: a very large one ("no deadline") would overflow the Duration
	// and land in the past.
	if ms, err := strconv.ParseFloat(r.Header.Get(HeaderDeadline), 64); (err == nil || errors.Is(err, strconv.ErrRange)) && !math.IsNaN(ms) {
		ms = math.Min(math.Max(ms, 0), maxDeadlineMs)
		rec.deadline = now.Add(time.Duration(ms * float64(time.Millisecond)))
	}
	return &Request{ID: rec.id, Class: rec.class, Tenant: rec.tenant, Cost: rt.Cost, Shard: rec.shard,
		Arrival: now, Deadline: rec.deadline}, rec
}

// writeShed answers 503. overload says whether the refusal is a sign of
// overload and counts against /ready.
func (s *Service) writeShed(w http.ResponseWriter, rec *record, reason Reason, overload bool) {
	s.metrics.Shed.Inc(rec.class.String(), string(reason))
	if overload {
		s.ready.Record(true)
	}
	w.Header().Set(HeaderShedReason, string(reason))
	w.Header().Set("Retry-After", "1")
	s.writeJSON(w, rec, http.StatusServiceUnavailable, map[string]any{"error": "overloaded", "reason": reason}, 0)
	s.logger.Warn("shed", "request_id", rec.id, "route", rec.route, "class", rec.class.String(), "tenant", rec.tenant,
		"shard", rec.shard, "attempt", rec.attempt, "reason", string(reason), "status", 503)
}

func (s *Service) writeJSON(w http.ResponseWriter, rec *record, code int, body any, queueWait time.Duration) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set(HeaderRequestID, rec.id)
	w.Header().Set("X-Class", rec.class.String())
	if code == http.StatusOK {
		w.Header().Set("X-Queue-Ms", strconv.FormatFloat(ms(queueWait), 'f', -1, 64))
	}
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(body)
	s.metrics.Requests.Inc(rec.route, strconv.Itoa(code))
}

// refuse answers a request that is wrong (4xx): counted and logged like any
// other, but it is neither served nor shed.
func (s *Service) refuse(w http.ResponseWriter, rec *record, code int, msg string) {
	s.writeJSON(w, rec, code, map[string]any{"error": msg}, 0)
	s.logger.Warn("refused", "request_id", rec.id, "route", rec.route, "class", rec.class.String(), "tenant", rec.tenant,
		"shard", rec.shard, "attempt", rec.attempt, "error", msg, "status", code)
}

// serve runs the admission control and then fn while holding a worker.
func (s *Service) serve(w http.ResponseWriter, r *http.Request, rt Route, key string,
	fn func(ctx context.Context, rec *record) (any, int)) {
	req, rec := s.newRequest(r, rt, key)
	s.admit(w, r, req, rec, fn)
}

func (s *Service) admit(w http.ResponseWriter, r *http.Request, req *Request, rec *record,
	fn func(ctx context.Context, rec *record) (any, int)) {
	permit, err := s.shards.For(rec.shard).Acquire(r.Context(), req)
	if err != nil {
		var se *ShedError
		if errors.As(err, &se) {
			// A deadline refused at arrival (never queued) is too short even
			// for an idle server: that says nothing about this node's load.
			doomed := se.Reason == ReasonDeadline && req.Enqueued().IsZero()
			s.writeShed(w, rec, se.Reason, !doomed)
			return
		}
		http.Error(w, err.Error(), http.StatusInternalServerError)
		return
	}
	defer permit.Release()
	defer func() {
		if v := recover(); v != nil {
			s.logger.Error("panic", "request_id", rec.id, "route", rec.route, "class", rec.class.String(), "tenant", rec.tenant,
				"shard", rec.shard, "attempt", rec.attempt, "error", fmt.Sprint(v), "status", http.StatusInternalServerError)
			s.writeJSON(w, rec, http.StatusInternalServerError, map[string]any{"error": "internal error"}, 0)
		}
	}()
	s.metrics.Served.Inc(rec.class.String())
	s.metrics.QueueWait.Observe(permit.QueueWait.Seconds())
	s.ready.Record(false)
	body, code := fn(r.Context(), rec)
	permit.Release() // the work is done: a client that reads slowly must not hold the worker
	s.writeJSON(w, rec, code, body, permit.QueueWait)
	elapsed := time.Since(rec.start)
	s.metrics.Duration.Observe(elapsed.Seconds())
	s.logger.Info("served", "request_id", rec.id, "route", rec.route, "class", rec.class.String(), "tenant", rec.tenant,
		"shard", rec.shard, "attempt", rec.attempt, "status", code, "queue_ms", ms(permit.QueueWait),
		"duration_ms", ms(elapsed))
}

type checkoutBody struct {
	Item string `json:"item"`
	Qty  *int   `json:"qty"` // nil: not sent, means 1
}

// readCheckout reads the whole body (at most maxBody) and checks it. A body
// that is too long, cut short or late is an error, never a shorter order.
func readCheckout(w http.ResponseWriter, r *http.Request) (item string, qty, code int, msg string) {
	data, err := io.ReadAll(http.MaxBytesReader(w, r.Body, maxBody))
	var tooLong *http.MaxBytesError
	switch {
	case errors.As(err, &tooLong):
		return "", 0, http.StatusRequestEntityTooLarge, "body over 64 KB"
	case errors.Is(err, os.ErrDeadlineExceeded):
		return "", 0, http.StatusRequestTimeout, "the body did not arrive in time"
	}
	// The body is in: the deadline must not fire while the request waits.
	_ = http.NewResponseController(w).SetReadDeadline(time.Time{})
	var body checkoutBody
	if err != nil || json.Unmarshal(data, &body) != nil || body.Item == "" {
		return "", 0, http.StatusBadRequest, `want JSON {"item":"sku-1","qty":1}`
	}
	if body.Qty == nil {
		return body.Item, 1, 0, ""
	}
	if *body.Qty < 1 {
		return "", 0, http.StatusBadRequest, "qty must be at least 1"
	}
	return body.Item, *body.Qty, 0, ""
}

// checkout is the only route with side effects. The admission decision
// (which accounts for the whole cost of the checkout against the deadline)
// is the last point where the request may be shed. After the first write
// it runs to completion on a context that the client's departure cannot
// cancel; a retry with the same Idempotency-Key gets the same order back,
// also when it arrives while the first attempt is still queued or running.
func (s *Service) checkout(w http.ResponseWriter, r *http.Request) {
	rt := Routes["checkout"]
	req, rec := s.newRequest(r, rt, "")
	item, qty, code, msg := readCheckout(w, r)
	if code != 0 {
		s.refuse(w, rec, code, msg)
		return
	}
	rec.shard = ShardOf(item, s.cfg.Shards)
	req.Shard = rec.shard
	key := r.Header.Get(HeaderIdemKey)
	if key == "" || len(key) > maxNameLen || len(rec.tenant) > maxNameLen {
		s.refuse(w, rec, http.StatusBadRequest, "Idempotency-Key header required (it and X-Tenant at most 200 bytes)")
		return
	}
	o, done, err := s.store.Claim(r.Context(), rec.tenant, key, item, qty)
	switch {
	case errors.Is(err, ErrKeyReused):
		s.refuse(w, rec, http.StatusUnprocessableEntity, err.Error())
		return
	case errors.Is(err, ErrKeyBusy):
		s.writeShed(w, rec, ReasonConcurrency, false)
		return
	case err != nil: // the client went away while it waited for the first attempt
		s.writeShed(w, rec, ReasonCancelled, false)
		return
	case done:
		// A replay costs a map lookup: answer it without taking a worker.
		s.writeJSON(w, rec, http.StatusOK, map[string]any{"order": o, "replayed": true}, 0)
		s.logger.Info("replayed", "request_id", rec.id, "route", rec.route, "class", rec.class.String(),
			"tenant", rec.tenant, "shard", rec.shard, "attempt", rec.attempt, "order_id", o.ID, "status", http.StatusOK)
		return
	}
	defer s.store.EndClaim(rec.tenant, key) // shed, failed or ordered: let the next one look
	s.admit(w, r, req, rec, func(ctx context.Context, rec *record) (any, int) {
		work := context.WithoutCancel(ctx) // from here on, finish what we start
		half := s.cost(rt) / 2
		s.cfg.Work(work, half)
		if err := s.store.Reserve(item, qty); err != nil {
			return map[string]any{"error": err.Error()}, http.StatusConflict
		}
		finished := false
		defer func() {
			if !finished { // a panic between the writes: give the units back
				s.store.Unreserve(item, qty)
			}
		}()
		s.cfg.Work(work, half)
		finished = true
		if s.cfg.BugShedBetweenWrites && !rec.deadline.IsZero() && !s.clock.Now().Before(rec.deadline) {
			// The bug: a second shed point after the first write. The
			// reservation stays and no order exists.
			s.metrics.Partial.Inc("after_reserve")
			return map[string]any{"error": "overloaded", "reason": ReasonDeadline}, http.StatusServiceUnavailable
		}
		o := s.store.CreateOrder(rec.tenant, key, item, qty, rec.shard)
		return map[string]any{"order": o, "replayed": false}, http.StatusOK
	})
}
