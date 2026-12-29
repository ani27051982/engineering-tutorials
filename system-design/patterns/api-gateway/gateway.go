// The gateway: one http.Handler that runs the edge concerns in a fixed
// order and then forwards to an upstream (or fans out to several).
//
//	request id -> safe path? -> route match -> authentication -> rate limit -> body size
//	-> response cache (GET) -> route timeout -> [retries -> bulkhead ->
//	breaker -> attempt timeout -> pooled connection] -> upstream
//
// Route match comes right after the request id because every later step
// reads per-route settings (public or not, body limit, timeout, retries,
// cache TTL). The cache sits before the timeout and the breaker on purpose:
// a hit costs no upstream budget and keeps being served while that
// upstream's breaker is open. The cheap rejections (401, 429, 413) come
// before anything that holds a connection or a goroutine for long. A path
// that the upstream could read differently is refused (400) before the
// match, because the match decides whether a token is needed.
//
// Author: Animesh Kumar Dubey

package gateway

import (
	"bytes"
	"context"
	"crypto/rand"
	"crypto/subtle"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"math"
	"net"
	"net/http"
	"os"
	"reflect"
	"runtime/debug"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// Options configure a gateway instance. Zero values pick sensible defaults.
type Options struct {
	Instance       string   // name in logs
	Clock          Clock    // for tokens, buckets, breaker, cache (nil: time.Now)
	Keys           *KeyRing // verifies bearer tokens (required for non-public routes)
	Limiter        Limiter  // per-client rate limiting (nil: none)
	Cache          *ResponseCache
	Breaker        BreakerConfig // zero: DefaultBreakerConfig
	Backoff        *Backoff      // nil: 25 ms base, 1 s cap
	RetryBudget    *RetryBudget  // nil: retries are not budgeted
	Sleep          func(ctx context.Context, d time.Duration) error
	NewTransport   func(UpstreamSpec) http.RoundTripper // nil: NewPooledTransport
	DefaultMaxBody int64                                // 0: 1 MiB
	BodyTimeout    time.Duration                        // 0: 10 s for the client to send its request body
	Logger         *slog.Logger                         // nil: discard
	RequestID      func() string                        // nil: 16 random hex digits
	AdminToken     string                               // "": /admin is disabled
}

// Metrics are everything the gateway counts; Registry serves GET /metrics.
type Metrics struct {
	Registry           *Registry
	Requests           *CounterVec   // route, code
	Duration           *HistogramVec // route
	Overhead           *HistogramVec // route: time spent in the gateway itself
	Rejections         *CounterVec   // route, reason
	UpstreamAttempts   *CounterVec   // upstream, outcome
	Retries            *CounterVec   // route, outcome
	Cache              *CounterVec   // route, result
	BreakerTransitions *CounterVec   // upstream, to
	AggregateParts     *CounterVec   // route, part, outcome
	UpstreamConns      *CounterVec   // upstream, reused
	Reloads            *CounterVec   // result
}

func newMetrics() *Metrics {
	r := NewRegistry()
	return &Metrics{
		Registry:           r,
		Requests:           r.NewCounterVec("gateway_requests_total", "Requests by route and status code.", "route", "code"),
		Duration:           r.NewHistogramVec("gateway_request_duration_seconds", "End-to-end latency by route.", nil, "route"),
		Overhead:           r.NewHistogramVec("gateway_overhead_seconds", "Latency added by the gateway (total minus time waiting on upstreams, retry back-off and the request body).", nil, "route"),
		Rejections:         r.NewCounterVec("gateway_rejections_total", "Requests the gateway answered itself, by reason.", "route", "reason"),
		UpstreamAttempts:   r.NewCounterVec("gateway_upstream_attempts_total", "Upstream attempts by outcome.", "upstream", "outcome"),
		Retries:            r.NewCounterVec("gateway_retries_total", "Retry decisions.", "route", "outcome"),
		Cache:              r.NewCounterVec("gateway_cache_total", "Response cache results.", "route", "result"),
		BreakerTransitions: r.NewCounterVec("gateway_breaker_transitions_total", "Circuit breaker state changes.", "upstream", "to"),
		AggregateParts:     r.NewCounterVec("gateway_aggregate_parts_total", "Fan-out part results.", "route", "part", "outcome"),
		UpstreamConns:      r.NewCounterVec("gateway_upstream_connections_total", "Connections used for upstream attempts, new or reused from the pool.", "upstream", "reused"),
		Reloads:            r.NewCounterVec("gateway_route_reloads_total", "Route table reloads.", "result"),
	}
}

// Gateway is one gateway instance. It is stateless apart from caches and
// counters, so any number of instances can run behind an L4 load balancer.
type Gateway struct {
	opts     Options
	clock    Clock
	router   Router
	M        *Metrics
	log      *slog.Logger
	backoff  *Backoff
	applyMu  sync.Mutex
	inflight atomic.Int64
}

// New builds a gateway from cfg.
func New(cfg Config, opts Options) (*Gateway, error) {
	if opts.Breaker == (BreakerConfig{}) {
		opts.Breaker = DefaultBreakerConfig()
	}
	if opts.DefaultMaxBody <= 0 {
		opts.DefaultMaxBody = 1 << 20
	}
	if opts.BodyTimeout <= 0 {
		opts.BodyTimeout = 10 * time.Second
	}
	g := &Gateway{opts: opts, clock: opts.Clock.orNow(), M: newMetrics(), log: opts.Logger, backoff: opts.Backoff}
	if g.log == nil {
		g.log = slog.New(slog.NewJSONHandler(io.Discard, nil))
	}
	if g.backoff == nil {
		g.backoff = NewBackoff(25*time.Millisecond, time.Second, 1)
	}
	r := g.M.Registry
	r.NewGaugeFunc("gateway_in_flight_requests", "Requests being served now.", nil, func() map[string]float64 {
		return map[string]float64{"": float64(g.inflight.Load())}
	})
	r.NewGaugeFunc("gateway_routes_version", "Version of the route table in use.", nil, func() map[string]float64 {
		return map[string]float64{"": float64(g.router.Load().Version)}
	})
	r.NewGaugeFunc("gateway_breaker_state", "0 closed, 1 half-open, 2 open.", []string{"upstream"}, func() map[string]float64 {
		out := map[string]float64{}
		for name, u := range g.router.Load().upstreams {
			out[JoinLabelValues(name)] = float64(u.Breaker.State())
		}
		return out
	})
	r.NewGaugeFunc("gateway_upstream_in_flight", "Requests in flight per upstream (bulkhead slots in use).", []string{"upstream"}, func() map[string]float64 {
		out := map[string]float64{}
		for name, u := range g.router.Load().upstreams {
			out[JoinLabelValues(name)] = float64(u.Bulkhead.InUse())
		}
		return out
	})
	if opts.Cache != nil {
		r.NewGaugeFunc("gateway_cache_entries", "Responses in the cache.", nil, func() map[string]float64 {
			return map[string]float64{"": float64(opts.Cache.Len())}
		})
	}
	if l, ok := opts.Limiter.(interface{ StoreErrors() int }); ok {
		r.NewCounterFunc("gateway_limiter_store_errors_total", "Calls to the shared rate-limit store that failed (the limiter then uses local buckets).", func() float64 {
			return float64(l.StoreErrors())
		})
	}
	t, err := g.build(cfg, nil)
	if err != nil {
		return nil, err
	}
	g.router.cur.Store(t)
	return g, nil
}

// build compiles cfg and attaches upstreams, reusing those of old whose
// name, URL and limit are unchanged (keeping their pools and breakers).
func (g *Gateway) build(cfg Config, old *Table) (*Table, error) {
	t, err := Compile(cfg)
	if err != nil {
		return nil, err
	}
	t.upstreams = map[string]*Upstream{}
	for _, spec := range cfg.Upstreams {
		if old != nil {
			if u, ok := old.upstreams[spec.Name]; ok && u.Spec == spec {
				t.upstreams[spec.Name] = u
				continue
			}
		}
		u, err := newUpstream(g, spec)
		if err != nil {
			return nil, err
		}
		t.upstreams[spec.Name] = u
	}
	if old != nil {
		// A route that did not change keeps its cached responses.
		before := map[string]*Route{}
		for _, r := range old.Routes() {
			before[r.Name] = r
		}
		for _, r := range t.Routes() {
			o := before[r.Name]
			same := o != nil && reflect.DeepEqual(o.RouteSpec, r.RouteSpec) && old.upstreams[r.Upstream] == t.upstreams[r.Upstream]
			for _, p := range r.Aggregate {
				same = same && old.upstreams[p.Upstream] == t.upstreams[p.Upstream]
			}
			if same {
				r.since = o.since
			}
		}
	}
	return t, nil
}

// Apply hot-reloads the configuration. In-flight requests finish on the
// table they started with; new requests see the new one, and never a
// response that was cached for a route as it was before. Nothing is
// dropped: the swap is one atomic pointer store, and upstreams that went
// away only lose their idle connections.
func (g *Gateway) Apply(cfg Config) error {
	g.applyMu.Lock()
	defer g.applyMu.Unlock()
	old := g.router.Load()
	if cfg.Version <= old.Version {
		g.M.Reloads.Inc("rejected")
		return fmt.Errorf("config version %d is not newer than %d", cfg.Version, old.Version)
	}
	t, err := g.build(cfg, old)
	if err != nil {
		g.M.Reloads.Inc("rejected")
		return err
	}
	g.router.cur.Store(t)
	g.router.reloads.Add(1)
	g.M.Reloads.Inc("ok")
	for name, u := range old.upstreams {
		if t.upstreams[name] != u {
			u.closeIdle()
		}
	}
	g.log.Info("routes reloaded", "instance", g.opts.Instance, "version", cfg.Version, "routes", len(cfg.Routes))
	return nil
}

// Table returns the route table in use.
func (g *Gateway) Table() *Table { return g.router.Load() }

// Upstream returns the named upstream of the current table (nil if none).
func (g *Gateway) Upstream(name string) *Upstream { return g.router.Load().upstreams[name] }

func (g *Gateway) sleep(ctx context.Context, d time.Duration) error {
	if g.opts.Sleep != nil {
		return g.opts.Sleep(ctx, d)
	}
	t := time.NewTimer(d)
	defer t.Stop()
	select {
	case <-t.C:
		return nil
	case <-ctx.Done():
		return ctx.Err()
	}
}

// ---------------------------------------------------------------------------
// per-request state

type statsKey struct{}

// reqStats travels in the request context. Fields written by upstream
// attempts (possibly in parallel for aggregate routes) are atomic.
type reqStats struct {
	id           string
	route        *Route
	upstreamPath string
	client       string
	fanout       bool         // aggregate route: the parts wait at the same time
	waitNanos    atomic.Int64 // not the gateway's own time: upstreams, back-off, the client's body
	attempts     atomic.Int32
	bodyFailed   atomic.Bool // an upstream's answer broke off after its headers
	mu           sync.Mutex
	reason       string
	cache        string
}

func (s *reqStats) setReason(r string) {
	s.mu.Lock()
	if s.reason == "" {
		s.reason = r
	}
	s.mu.Unlock()
}

// waited adds time that one upstream call spent waiting. The parts of an
// aggregate route wait side by side, so there aggregate adds the time once.
func (s *reqStats) waited(d time.Duration) {
	if s != nil && !s.fanout {
		s.waitNanos.Add(int64(d))
	}
}

func statsFrom(ctx context.Context) *reqStats {
	s, _ := ctx.Value(statsKey{}).(*reqStats)
	return s
}

// statusWriter remembers the status and can tee the body for the cache.
type statusWriter struct {
	http.ResponseWriter
	code    int
	before  func(code int) // called once, before the client sees the status
	tee     *bytes.Buffer
	teeMax  int
	written int64
}

func (w *statusWriter) WriteHeader(code int) {
	// 1xx (such as 103 Early Hints) comes before the real status.
	if w.code == 0 && code >= 200 {
		w.setCode(code)
	}
	w.ResponseWriter.WriteHeader(code)
}

func (w *statusWriter) setCode(code int) {
	w.code = code
	if w.before != nil {
		w.before(code)
	}
}

func (w *statusWriter) Write(p []byte) (int, error) {
	if w.code == 0 {
		w.setCode(http.StatusOK)
	}
	if w.tee != nil {
		if w.tee.Len()+len(p) <= w.teeMax {
			w.tee.Write(p)
		} else {
			w.tee = nil // too big to cache; stop copying
		}
	}
	n, err := w.ResponseWriter.Write(p)
	w.written += int64(n)
	return n, err
}

// Flush lets streamed responses through (ReverseProxy flushes).
func (w *statusWriter) Flush() {
	if f, ok := w.ResponseWriter.(http.Flusher); ok {
		f.Flush()
	}
}

// ---------------------------------------------------------------------------
// the handler

// Handler returns the full HTTP surface: GET /health, GET /metrics,
// /admin/* (when AdminToken is set) and everything else through the
// gateway pipeline.
func (g *Gateway) Handler() http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		g.limitBodyTime(w, r)
		switch {
		case r.URL.Path == "/health" && r.Method == http.MethodGet:
			w.Header().Set("Content-Type", "application/json")
			_, _ = fmt.Fprintf(w, `{"status":"ok","instance":%q,"routes_version":%d}`+"\n", g.opts.Instance, g.router.Load().Version)
		case r.URL.Path == "/metrics" && r.Method == http.MethodGet:
			w.Header().Set("Content-Type", "text/plain; version=0.0.4")
			g.M.Registry.WritePrometheus(w)
		case strings.HasPrefix(r.URL.Path, "/admin/") && g.opts.AdminToken != "":
			g.serveAdmin(w, r)
		default:
			g.ServeHTTP(w, r)
		}
	})
}

// limitBodyTime gives the client BodyTimeout to send the request body. It
// comes first, also before a rejection: net/http reads the rest of the body
// before it sends the answer, so without a deadline a client that announces
// a body and never sends it would hold a goroutine and a connection for ever.
func (g *Gateway) limitBodyTime(w http.ResponseWriter, r *http.Request) {
	if r.Body != nil && r.Body != http.NoBody {
		_ = http.NewResponseController(w).SetReadDeadline(time.Now().Add(g.opts.BodyTimeout))
	}
}

// validRequestID accepts a client's id only if it is short and plain, so
// it can go into logs and headers without escaping problems.
func validRequestID(id string) bool {
	if id == "" || len(id) > 64 {
		return false
	}
	for _, c := range id {
		if !(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '-' || c == '_' || c == '.') {
			return false
		}
	}
	return true
}

func (g *Gateway) newRequestID() string {
	if g.opts.RequestID != nil {
		return g.opts.RequestID()
	}
	var b [8]byte
	_, _ = rand.Read(b[:])
	return hex.EncodeToString(b[:])
}

// ServeHTTP runs the gateway pipeline for one request.
func (g *Gateway) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	start := time.Now()
	g.inflight.Add(1)
	defer g.inflight.Add(-1)
	g.limitBodyTime(w, r)

	// 1. Request id: keep the client's if it is sane, else make one.
	id := r.Header.Get("X-Request-Id")
	if !validRequestID(id) {
		id = g.newRequestID()
	}
	w.Header().Set("X-Request-Id", id)
	st := &reqStats{id: id}
	sw := &statusWriter{ResponseWriter: w}
	ctx := context.WithValue(r.Context(), statsKey{}, st)
	r = r.WithContext(ctx)
	routeName := "none"
	defer func() {
		// A panic must not end as a closed connection that is counted as 200.
		// ErrAbortHandler is not a bug: ReverseProxy uses it to cut off an
		// answer whose upstream broke off in the middle.
		panicked := recover()
		if panicked != nil && panicked != http.ErrAbortHandler {
			g.log.Error("panic", "instance", g.opts.Instance, "request_id", id, "panic", fmt.Sprint(panicked), "stack", string(debug.Stack()))
			if sw.code == 0 {
				st.setReason("panic")
				writeJSONError(sw, http.StatusInternalServerError, "panic")
				panicked = nil
			}
		}
		if panicked != nil {
			defer panic(http.ErrAbortHandler)
		}
		code := sw.code
		if code == 0 {
			code = http.StatusOK
		}
		total := time.Since(start)
		overhead := total - time.Duration(st.waitNanos.Load())
		if overhead < 0 {
			overhead = 0
		}
		g.M.Requests.Inc(routeName, strconv.Itoa(code))
		g.M.Duration.Observe(total.Seconds(), routeName)
		g.M.Overhead.Observe(overhead.Seconds(), routeName)
		upstream := ""
		if st.route != nil {
			upstream = st.route.Upstream
		}
		g.log.Info("request", "instance", g.opts.Instance, "request_id", id, "method", r.Method, "path", r.URL.Path,
			"route", routeName, "upstream", upstream, "client", st.client, "status", code,
			"duration_ms", float64(total.Microseconds())/1000, "overhead_ms", float64(overhead.Microseconds())/1000,
			"attempts", st.attempts.Load(), "cache", st.cache, "reason", st.reason)
	}()

	// 2. Route match, on one table snapshot for the whole request. A path
	// that a service could read in another way than the table is refused.
	if UnsafePath(r.URL) {
		g.reject(sw, st, routeName, http.StatusBadRequest, "bad_path")
		return
	}
	tbl := g.router.Load()
	route, err := tbl.Match(r.Host, r.Method, r.URL.Path)
	if err != nil {
		code, reason := http.StatusNotFound, "no_route"
		if errors.Is(err, ErrMethodNotAllowed) {
			code, reason = http.StatusMethodNotAllowed, "method_not_allowed"
			sw.Header().Set("Allow", strings.Join(tbl.AllowedMethods(r.Host, r.URL.Path), ", "))
		}
		g.reject(sw, st, routeName, code, reason)
		return
	}
	routeName = route.Name
	st.route = route
	st.upstreamPath = route.RewritePath(r.URL.Path)
	if route.Deprecated {
		sw.Header().Set("Deprecation", "true")
	}

	// 3. Authentication, checked locally with the key ring. A public route
	// needs no token, but one that is sent is checked all the same.
	client, tier, scope := "", "", ""
	if token, ok := bearer(r); ok || !route.Public {
		if !ok {
			sw.Header().Set("WWW-Authenticate", "Bearer")
			g.reject(sw, st, routeName, http.StatusUnauthorized, authReason(ErrNoToken))
			return
		}
		if g.opts.Keys == nil {
			g.reject(sw, st, routeName, http.StatusUnauthorized, "no_keys")
			return
		}
		claims, err := g.opts.Keys.Verify(token)
		if err != nil {
			sw.Header().Set("WWW-Authenticate", `Bearer error="invalid_token"`)
			g.reject(sw, st, routeName, http.StatusUnauthorized, authReason(err))
			return
		}
		client, tier, scope = claims.Subject, claims.Tier, claims.Subject
	} else {
		client = "ip:" + clientIP(r)
	}
	st.client = client

	// 4. Per-client rate limit.
	if g.opts.Limiter != nil {
		d := g.opts.Limiter.Allow(client, tier, g.clock())
		sw.Header().Set("X-RateLimit-Limit", strconv.FormatFloat(d.Limit.Rate, 'g', -1, 64))
		if !d.Allowed {
			sw.Header().Set("Retry-After", strconv.Itoa(int(math.Ceil(d.RetryAfter.Seconds()))))
			sw.Header().Set("X-RateLimit-Remaining", "0")
			g.reject(sw, st, routeName, http.StatusTooManyRequests, "rate_limited")
			return
		}
		sw.Header().Set("X-RateLimit-Remaining", strconv.FormatFloat(d.Remaining, 'f', 0, 64))
	}

	// 5. Request size limit. The body is read (up to the limit) so that a
	// retry can send it again.
	maxBody := route.MaxBodyBytes
	if maxBody <= 0 {
		maxBody = g.opts.DefaultMaxBody
	}
	if r.ContentLength > maxBody {
		g.reject(sw, st, routeName, http.StatusRequestEntityTooLarge, "body_too_large")
		return
	}
	if r.Body != nil && r.Body != http.NoBody {
		readStart := time.Now()
		body, err := io.ReadAll(io.LimitReader(r.Body, maxBody+1))
		st.waited(time.Since(readStart))
		if errors.Is(err, os.ErrDeadlineExceeded) {
			sw.Header().Set("Connection", "close")
			g.reject(sw, st, routeName, http.StatusRequestTimeout, "body_timeout")
			return
		}
		if err != nil {
			g.reject(sw, st, routeName, http.StatusBadRequest, "body_read_error")
			return
		}
		if int64(len(body)) > maxBody {
			g.reject(sw, st, routeName, http.StatusRequestEntityTooLarge, "body_too_large")
			return
		}
		// The body is here; the deadline must not cut off a longer answer.
		_ = http.NewResponseController(w).SetReadDeadline(time.Time{})
		r.Body = io.NopCloser(bytes.NewReader(body))
		r.ContentLength = int64(len(body))
		r.GetBody = func() (io.ReadCloser, error) { return io.NopCloser(bytes.NewReader(body)), nil }
	}

	// 6. Response cache for GETs.
	if g.opts.Cache != nil && route.CacheTTLMs > 0 && r.Method == http.MethodGet {
		if !route.Public {
			scope = client
		} else {
			scope = ""
		}
		g.serveCached(sw, r, st, route, tbl, scope)
		return
	}
	// A successful write through this instance invalidates its cached
	// copies of the path (read-your-writes on this instance). It does so
	// before the client gets the answer, or the client's next read could
	// still find the old copy.
	if g.opts.Cache != nil && r.Method != http.MethodGet && r.Method != http.MethodHead {
		sw.before = func(code int) {
			if code >= 400 {
				return
			}
			if n := g.opts.Cache.InvalidatePath(r.URL.Path); n > 0 {
				g.M.Cache.Add(float64(n), routeName, "invalidated")
			}
		}
	}
	g.forward(sw, r, route, tbl)
}

// forward applies the route timeout and sends the request on.
func (g *Gateway) forward(w http.ResponseWriter, r *http.Request, route *Route, tbl *Table) {
	ctx, cancel := context.WithTimeout(r.Context(), route.Timeout())
	defer cancel()
	r = r.WithContext(ctx)
	if len(route.Aggregate) > 0 {
		g.aggregate(w, r, route, tbl)
		return
	}
	tbl.upstreams[route.Upstream].proxy.ServeHTTP(w, r)
}

func (g *Gateway) serveCached(sw *statusWriter, r *http.Request, st *reqStats, route *Route, tbl *Table, scope string) {
	// The route timeout covers the wait for another request's answer, too.
	ctx, cancel := context.WithTimeout(r.Context(), route.Timeout())
	defer cancel()
	r = r.WithContext(ctx)
	c := g.opts.Cache
	key := CacheKey(route.Name+"@"+strconv.Itoa(route.since), normalizeHost(r.Host), r.URL.Path, r.URL.RawQuery, scope)
	if resp, ok := c.Get(key); ok {
		g.writeCached(sw, resp, "HIT")
		st.cache = "hit"
		g.M.Cache.Inc(route.Name, "hit")
		return
	}
	f, leader := c.Join(key, r.URL.Path)
	if !leader {
		waitStart := time.Now()
		select {
		case <-f.done:
			st.waited(time.Since(waitStart))
		case <-ctx.Done(): // f.resp may be being written now: do not touch it
			st.waited(time.Since(waitStart))
			writeUpstreamError(sw, r, ctx.Err())
			return
		}
		if f.resp != nil {
			g.writeCached(sw, f.resp, "HIT")
			st.cache = "coalesced"
			g.M.Cache.Inc(route.Name, "coalesced")
			return
		}
		// The leader's answer was not cacheable: go to the upstream ourselves.
		st.cache = "miss"
		g.M.Cache.Inc(route.Name, "miss")
		sw.Header().Set("X-Cache", "MISS")
		g.forward(sw, r, route, tbl)
		return
	}
	var stored *CachedResponse
	defer func() { c.Finish(key, f, stored) }()
	st.cache = "miss"
	g.M.Cache.Inc(route.Name, "miss")
	sw.Header().Set("X-Cache", "MISS")
	limit := c.MaxEntryBytes
	if limit <= 0 {
		limit = 1 << 20
	}
	sw.tee, sw.teeMax = &bytes.Buffer{}, limit
	g.forward(sw, r, route, tbl)
	if sw.tee == nil || st.bodyFailed.Load() || sw.Header().Get("X-Partial") != "" {
		return // too big, cut off, or without the parts that failed
	}
	ttl := TTLFor(time.Duration(route.CacheTTLMs)*time.Millisecond, sw.code, sw.Header())
	resp := &CachedResponse{Status: sw.code, Header: cacheableHeaders(sw.Header()), Body: append([]byte(nil), sw.tee.Bytes()...)}
	if c.put(key, r.URL.Path, resp, ttl, f) {
		stored = resp
		g.M.Cache.Inc(route.Name, "stored")
	}
}

var uncachedHeaders = map[string]bool{"X-Request-Id": true, "X-Cache": true, "X-Ratelimit-Limit": true,
	"X-Ratelimit-Remaining": true, "Date": true, "Content-Length": true, "Set-Cookie": true, "Age": true,
	"Connection": true, "Transfer-Encoding": true, "Deprecation": true}

func cacheableHeaders(h http.Header) http.Header {
	out := http.Header{}
	for k, v := range h {
		if !uncachedHeaders[http.CanonicalHeaderKey(k)] {
			out[k] = append([]string(nil), v...)
		}
	}
	return out
}

func (g *Gateway) writeCached(w http.ResponseWriter, resp *CachedResponse, label string) {
	for k, v := range resp.Header {
		w.Header()[k] = append([]string(nil), v...)
	}
	age := g.clock().Sub(resp.StoredAt)
	w.Header().Set("Age", strconv.Itoa(int(age.Seconds())))
	w.Header().Set("X-Cache", label)
	w.Header().Set("Content-Length", strconv.Itoa(len(resp.Body)))
	w.WriteHeader(resp.Status)
	_, _ = w.Write(resp.Body)
}

func (g *Gateway) reject(w http.ResponseWriter, st *reqStats, route string, code int, reason string) {
	st.setReason(reason)
	g.M.Rejections.Inc(route, reason)
	writeJSONError(w, code, reason)
}

func bearer(r *http.Request) (string, bool) {
	h := r.Header.Get("Authorization")
	if len(h) > 7 && strings.EqualFold(h[:7], "Bearer ") {
		return strings.TrimSpace(h[7:]), true
	}
	return "", false
}

// clientIP is the TCP peer. The gateway is the edge, so X-Forwarded-For
// from the client is not trusted (anyone could send any value). Behind an
// L4 balancer that rewrites source addresses, use the PROXY protocol.
func clientIP(r *http.Request) string {
	if h, _, err := net.SplitHostPort(r.RemoteAddr); err == nil {
		return h
	}
	return r.RemoteAddr
}

// ---------------------------------------------------------------------------
// admin API (demo only: protect it with mTLS and an internal port in production)

// maxAdminSeconds bounds ttl_s and grace_s (one year).
const maxAdminSeconds = 365 * 24 * 3600

func (g *Gateway) serveAdmin(w http.ResponseWriter, r *http.Request) {
	if subtle.ConstantTimeCompare([]byte(r.Header.Get("X-Admin-Token")), []byte(g.opts.AdminToken)) != 1 {
		writeJSONError(w, http.StatusUnauthorized, "admin_token")
		return
	}
	reply := func(v any) {
		w.Header().Set("Content-Type", "application/json")
		enc := json.NewEncoder(w)
		enc.SetIndent("", "  ")
		_ = enc.Encode(v)
	}
	switch {
	case r.URL.Path == "/admin/routes" && r.Method == http.MethodGet:
		reply(g.router.Load().Config)
	case r.URL.Path == "/admin/routes" && r.Method == http.MethodPut:
		var cfg Config
		dec := json.NewDecoder(io.LimitReader(r.Body, 1<<20))
		dec.DisallowUnknownFields() // a misspelt field would silently get its default
		if err := dec.Decode(&cfg); err != nil {
			writeJSONError(w, http.StatusBadRequest, "bad_json")
			return
		}
		if err := g.Apply(cfg); err != nil {
			w.Header().Set("Content-Type", "application/json")
			w.WriteHeader(http.StatusBadRequest)
			_ = json.NewEncoder(w).Encode(map[string]string{"error": err.Error()})
			return
		}
		reply(map[string]int{"version": cfg.Version})
	case r.URL.Path == "/admin/tokens" && r.Method == http.MethodPost:
		q := r.URL.Query()
		ttl := 3600
		if q.Has("ttl_s") {
			var err error
			if ttl, err = strconv.Atoi(q.Get("ttl_s")); err != nil || ttl < 1 || ttl > maxAdminSeconds {
				writeJSONError(w, http.StatusBadRequest, "bad_ttl_s")
				return
			}
		}
		if q.Get("sub") == "" || g.opts.Keys == nil {
			writeJSONError(w, http.StatusBadRequest, "sub_required")
			return
		}
		tok, err := g.opts.Keys.Sign(Claims{Subject: q.Get("sub"), Tier: q.Get("tier"), Expiry: g.clock().Add(time.Duration(ttl) * time.Second).Unix()})
		if err != nil {
			writeJSONError(w, http.StatusInternalServerError, "sign_failed")
			return
		}
		reply(map[string]string{"token": tok, "kid": g.opts.Keys.Active()})
	case r.URL.Path == "/admin/keys/rotate" && r.Method == http.MethodPost:
		kid := r.URL.Query().Get("kid")
		// No default: 0 retires the old key at once, and every token in use
		// with it, so the caller has to say so.
		grace, err := strconv.Atoi(r.URL.Query().Get("grace_s"))
		if err != nil || grace < 0 || grace > maxAdminSeconds {
			writeJSONError(w, http.StatusBadRequest, "bad_grace_s")
			return
		}
		secret := make([]byte, 32)
		_, _ = rand.Read(secret)
		if err := g.opts.Keys.Rotate(kid, secret, time.Duration(grace)*time.Second); err != nil {
			writeJSONError(w, http.StatusBadRequest, "rotate_failed")
			return
		}
		reply(map[string]any{"active": g.opts.Keys.Active(), "keys": g.opts.Keys.States()})
	case r.URL.Path == "/admin/breakers" && r.Method == http.MethodGet:
		out := map[string]string{}
		for name, u := range g.router.Load().upstreams {
			out[name] = u.Breaker.State().String()
		}
		reply(out)
	default:
		writeJSONError(w, http.StatusNotFound, "no_admin_endpoint")
	}
}
