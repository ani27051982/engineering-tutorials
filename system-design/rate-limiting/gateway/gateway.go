// Package gateway is the HTTP face of the lesson: an API gateway node that
// enforces hierarchical quotas (global, tenant, user, endpoint) against a
// shared store, answers with RateLimit-* headers and 429s, logs one
// structured line per request with its request id, and serves GET /metrics
// in the Prometheus text format.
//
// Author: Animesh Kumar Dubey
package gateway

import (
	"encoding/json"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"strconv"
	"strings"
	"sync/atomic"
	"time"

	ratelimit "tutorials/system-design/rate-limiting"
	"tutorials/system-design/rate-limiting/distributed"
	"tutorials/system-design/rate-limiting/metrics"
)

// Config wires a gateway node.
type Config struct {
	Clock    ratelimit.Clock      // time for the limiter (SystemClock in production)
	Backend  distributed.Backend  // the shared store (Store or Cluster)
	Net      distributed.Network  // nil: Healthy. A *distributed.Switch enables POST /admin/store
	Timeout  time.Duration        // store call timeout
	Breaker  *distributed.Breaker // nil: no breaker
	Mode     distributed.FailMode // what to do when the store fails
	Quotas   distributed.Quotas
	Global   distributed.GlobalLevel // nil: no global level
	Fallback ratelimit.Limiter       // FailLocal's local limiter; the guard passes the tenant key
	Log      io.Writer               // structured JSON logs; nil discards them
	Registry *metrics.Registry       // nil: a new one
}

// Gateway is an http.Handler.
type Gateway struct {
	cfg   Config
	h     *distributed.Hierarchy
	guard *distributed.Guard
	reg   *metrics.Registry
	log   *slog.Logger
	ids   atomic.Int64
	mux   *http.ServeMux
	lat   metrics.Histogram
}

// New builds a gateway from cfg.
func New(cfg Config) *Gateway {
	if cfg.Clock == nil {
		cfg.Clock = ratelimit.SystemClock{}
	}
	if cfg.Registry == nil {
		cfg.Registry = metrics.New()
	}
	if cfg.Log == nil {
		cfg.Log = io.Discard
	}
	if cfg.Fallback == nil {
		cfg.Fallback = ratelimit.NewGCRA(cfg.Quotas.Tenant.Burst, float64(time.Second)/float64(cfg.Quotas.Tenant.Period), cfg.Clock)
	}
	g := &Gateway{cfg: cfg, reg: cfg.Registry}
	g.guard = &distributed.Guard{Backend: cfg.Backend, Net: cfg.Net, Timeout: cfg.Timeout, Breaker: cfg.Breaker,
		Mode: cfg.Mode, Local: cfg.Fallback}
	g.h = &distributed.Hierarchy{G: g.guard, Q: cfg.Quotas, Global: cfg.Global}
	g.log = slog.New(slog.NewJSONHandler(cfg.Log, nil))
	g.lat = g.reg.Histogram("ratelimit_decision_latency_seconds", "Time to reach a rate-limit decision.", nil)
	// Create the error counters up front so they read 0 rather than missing.
	g.reg.Counter("ratelimit_store_errors_total", "Store calls that failed or timed out.")
	g.reg.Counter("ratelimit_fail_open_total", "Requests admitted because the store could not answer (fail-open).")
	g.reg.Counter("ratelimit_breaker_short_circuits_total", "Requests decided without calling the store because the breaker was open.")
	g.mux = http.NewServeMux()
	g.mux.HandleFunc("/api/", g.api)
	g.mux.HandleFunc("/metrics", g.metrics)
	g.mux.HandleFunc("/health", func(w http.ResponseWriter, _ *http.Request) { _, _ = io.WriteString(w, "ok\n") })
	g.mux.HandleFunc("/admin/store", g.adminStore)
	return g
}

// Registry exposes the metrics (tests read it directly).
func (g *Gateway) Registry() *metrics.Registry { return g.reg }

// ServeHTTP implements http.Handler.
func (g *Gateway) ServeHTTP(w http.ResponseWriter, r *http.Request) { g.mux.ServeHTTP(w, r) }

func (g *Gateway) requestID(r *http.Request) string {
	if id := r.Header.Get("X-Request-Id"); id != "" && len(id) <= 128 {
		return id
	}
	return "req-" + strconv.FormatInt(g.ids.Add(1), 10)
}

// api handles GET /api/<endpoint>: X-Tenant and X-User name the caller.
func (g *Gateway) api(w http.ResponseWriter, r *http.Request) {
	began := time.Now()
	id := g.requestID(r)
	w.Header().Set("X-Request-Id", id)
	// Braces in the tenant would change the keys' hash tag: "}" makes the
	// tag empty, the tenant, user and endpoint keys land on different
	// slots, the script fails with CROSSSLOT and a fail-open node admits
	// everything. So strip them, and never let the tenant end up empty.
	tenant := strings.NewReplacer("{", "", "}", "").Replace(r.Header.Get("X-Tenant"))
	if tenant == "" {
		tenant = "anonymous"
	}
	user := r.Header.Get("X-User")
	if user == "" {
		user = "ip:" + ratelimit.ByIP(r)
	}
	endpoint := "/" + strings.TrimPrefix(r.URL.Path, "/api/")

	res, level := g.h.Decide(tenant, user, endpoint, g.cfg.Clock.Now())
	elapsed := time.Since(began) + res.Latency
	g.lat.ObserveDuration(elapsed)
	g.count(tenant, res, level)

	d := res.Decision
	if !res.Degraded || g.cfg.Mode != distributed.FailOpen {
		ratelimit.SetHeaders(w.Header(), d)
	}
	g.log.Info("ratelimit decision", "request_id", id, "tenant", tenant, "user", user, "endpoint", endpoint,
		"allowed", d.Allowed, "rejected_by", level, "remaining", d.Remaining, "outcome", res.Outcome.String(),
		"latency_us", elapsed.Microseconds())
	w.Header().Set("Content-Type", "application/json")
	if !d.Allowed {
		w.Header().Set("Retry-After", strconv.Itoa(ratelimit.RetryAfterSeconds(d.RetryAfter)))
		w.WriteHeader(http.StatusTooManyRequests)
		_ = json.NewEncoder(w).Encode(map[string]any{
			"error": "rate limit exceeded", "level": level, "request_id": id,
			"retry_after_s": ratelimit.RetryAfterSeconds(d.RetryAfter),
		})
		return
	}
	_ = json.NewEncoder(w).Encode(map[string]any{"ok": true, "tenant": tenant, "endpoint": endpoint, "request_id": id})
}

func (g *Gateway) count(tenant string, res distributed.Result, level string) {
	decision := "allowed"
	if !res.Decision.Allowed {
		decision = "limited"
	}
	g.reg.Counter("ratelimit_requests_total", "Rate-limit decisions by tenant.", "tenant", tenant, "decision", decision).Inc()
	if !res.Decision.Allowed {
		if level == distributed.LevelNone {
			level = "store-unavailable"
		}
		g.reg.Counter("ratelimit_limited_total", "Rejected requests by the level that rejected them.", "level", level).Inc()
	}
	switch res.Outcome {
	case distributed.FromFallback:
		g.reg.Counter("ratelimit_store_errors_total", "Store calls that failed or timed out.").Inc()
	case distributed.ShortCircuit:
		g.reg.Counter("ratelimit_breaker_short_circuits_total", "Requests decided without calling the store because the breaker was open.").Inc()
	}
	if res.Degraded && g.cfg.Mode == distributed.FailOpen {
		g.reg.Counter("ratelimit_fail_open_total", "Requests admitted because the store could not answer (fail-open).").Inc()
	}
}

func (g *Gateway) metrics(w http.ResponseWriter, _ *http.Request) {
	state := 0.0
	if g.cfg.Breaker != nil {
		state = float64(g.cfg.Breaker.State())
	}
	g.reg.Gauge("ratelimit_breaker_state", "Circuit breaker state: 0 closed, 1 open, 2 half-open.").Set(state)
	w.Header().Set("Content-Type", "text/plain; version=0.0.4; charset=utf-8")
	_ = g.reg.WriteText(w)
}

// adminStore lets a demo take the store down: POST /admin/store?down=true.
func (g *Gateway) adminStore(w http.ResponseWriter, r *http.Request) {
	sw, ok := g.cfg.Net.(*distributed.Switch)
	if !ok || r.Method != http.MethodPost {
		http.Error(w, "fault injection needs POST and a Switch network", http.StatusBadRequest)
		return
	}
	down := r.URL.Query().Get("down") == "true"
	sw.SetDown(down)
	fmt.Fprintf(w, "store down=%v\n", down)
}

// DefaultQuotas are the limits `make run` serves with: small enough to hit
// with a curl loop. Per tenant 50 req/s (burst 50), per user 10 req/s
// (burst 10), and /search capped at 20 req/s per tenant.
func DefaultQuotas() distributed.Quotas {
	return distributed.Quotas{
		Tenant:    ratelimit.NewGCRAPolicy(50, 50),
		User:      ratelimit.NewGCRAPolicy(10, 10),
		Endpoints: map[string]ratelimit.GCRAPolicy{"/search": ratelimit.NewGCRAPolicy(20, 20)},
	}
}

// DefaultConfig is the single-node setup used by cmd/server, the real HTTP
// load test and the integration tests: an in-process 4-shard cluster
// behind a Switch network (so the store can be taken down), a 50 ms
// timeout, a breaker (5 failures, 2 s cooldown), and a weighted fair
// global level of 200 req/s.
func DefaultConfig(clock ratelimit.Clock, mode distributed.FailMode, log io.Writer) Config {
	return Config{
		Clock:   clock,
		Backend: distributed.NewCluster(4, clock),
		Net:     &distributed.Switch{},
		Timeout: 50 * time.Millisecond,
		Breaker: distributed.NewBreaker(5, 2*time.Second),
		Mode:    mode,
		Quotas:  DefaultQuotas(),
		Global:  &distributed.FairQuota{Capacity: 200, Interval: time.Second, Weights: map[string]float64{"premium": 3}},
		Log:     log,
	}
}

// ParseFailMode reads "open", "closed" or "local".
func ParseFailMode(s string) (distributed.FailMode, error) {
	switch s {
	case "open":
		return distributed.FailOpen, nil
	case "closed":
		return distributed.FailClosed, nil
	case "local":
		return distributed.FailLocal, nil
	}
	return 0, fmt.Errorf("unknown fail mode %q (want open, closed or local)", s)
}
