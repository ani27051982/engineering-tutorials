// The HTTP service of the lesson: a small product API that calls a
// downstream service through per-endpoint (or per-host) circuit breakers,
// retries with a budget, per-attempt timeouts and fallbacks, and exposes
// GET /metrics (Prometheus text), GET /breakers (JSON) and GET /health.
//
// Author: Animesh Kumar Dubey

package breaker

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"math"
	"math/rand/v2"
	"net/http"
	"net/url"
	"runtime/debug"
	"strconv"
	"strings"
	"sync/atomic"
	"time"
)

// StatusError is a downstream answer with an unexpected status code.
type StatusError struct{ Code int }

func (e *StatusError) Error() string { return fmt.Sprintf("downstream answered %d", e.Code) }

// ServiceConfig configures NewService.
type ServiceConfig struct {
	// DownstreamURL is the base URL of the dependency, such as http://127.0.0.1:9000.
	DownstreamURL string
	// Scope splits breakers per endpoint (default) or per host.
	Scope Scope
	// Breaker is the base breaker config (Name is set per key, Clock is taken
	// from below). WindowSize 0 means DefaultConfig as a whole.
	Breaker Config
	// Retry is the retry policy; nil means one attempt.
	Retry *RetryPolicy
	// Timeout is the per-attempt deadline (default 1 s).
	Timeout time.Duration
	// CacheMaxStale bounds how old a cached fallback may be (default 5 min).
	CacheMaxStale time.Duration
	// Clock drives the breakers and the cache (default wall clock). The retry
	// budget keeps the clock it was built with: pass it the same one.
	Clock Clock
	// Client calls the dependency (default: a client with a tuned transport).
	Client *http.Client
	// Logger gets one JSON line per product request and one per breaker transition.
	Logger *slog.Logger
	// MaxBreakers caps the breaker group (default 1,000).
	MaxBreakers int
	// Seed seeds the jitter of the breakers' open durations. 0 draws a random
	// seed, so that instances built from the same config do not probe in lockstep.
	Seed uint64
	// Sleep waits between retries (default: real sleep).
	Sleep func(ctx context.Context, d time.Duration) error
}

// ServiceMetrics are the metrics the service records.
type ServiceMetrics struct {
	Registry    *Registry
	Calls       *CounterVec // circuit_breaker_calls_total{breaker,outcome}
	Slow        *CounterVec // circuit_breaker_slow_calls_total{breaker}
	Transitions *CounterVec // circuit_breaker_transitions_total{breaker,from,to}
	Fallbacks   *CounterVec // fallback_responses_total{route,source}
	Retries     *CounterVec // retries_total{outcome}
	Requests    *CounterVec // http_requests_total{route,code}
	Duration    *Histogram  // http_request_duration_seconds
	Attempts    *Histogram  // downstream_attempt_duration_seconds
	inflight    atomic.Int64
}

// Inflight returns the number of downstream attempts in flight.
func (m *ServiceMetrics) Inflight() int64 { return m.inflight.Load() }

// Service is the HTTP service. Build it with NewService.
type Service struct {
	cfg     ServiceConfig
	base    string // without a trailing slash: paths start with one
	host    string
	group   *Group
	caller  *Caller
	client  *http.Client
	logger  *slog.Logger
	metrics *ServiceMetrics
	reqSeq  atomic.Int64

	price *Fallback[Price]
	stock *Fallback[Stock]
	recs  *Fallback[Recs]
}

// NewService builds the service.
func NewService(cfg ServiceConfig) (*Service, error) {
	u, err := url.Parse(cfg.DownstreamURL)
	if err != nil || u.Host == "" {
		return nil, fmt.Errorf("bad DownstreamURL %q", cfg.DownstreamURL)
	}
	if cfg.Timeout <= 0 {
		cfg.Timeout = time.Second
	}
	if cfg.CacheMaxStale <= 0 {
		cfg.CacheMaxStale = 5 * time.Minute
	}
	clock := clockOrReal(cfg.Clock)
	logger := cfg.Logger
	if logger == nil {
		logger = slog.New(slog.NewJSONHandler(io.Discard, nil))
	}
	client := cfg.Client
	if client == nil {
		client = &http.Client{Transport: &http.Transport{MaxIdleConnsPerHost: 256, MaxIdleConns: 256, IdleConnTimeout: 90 * time.Second}}
	}
	if cfg.Breaker.WindowSize == 0 {
		cfg.Breaker = DefaultConfig("")
	}
	cfg.Breaker.Clock = clock

	if _, err := New(cfg.Breaker); err != nil {
		return nil, err // now, and not as a panic on the first request
	}
	if cfg.Seed == 0 {
		cfg.Seed = rand.Uint64()
	}

	reg := NewRegistry()
	m := &ServiceMetrics{
		Registry:    reg,
		Calls:       reg.NewCounterVec("circuit_breaker_calls_total", "Calls seen by each breaker: success, failure, rejected, canceled (the caller gave up: no outcome), or late (result from an earlier state, ignored).", "breaker", "outcome"),
		Slow:        reg.NewCounterVec("circuit_breaker_slow_calls_total", "Permitted calls slower than the slow-call threshold.", "breaker"),
		Transitions: reg.NewCounterVec("circuit_breaker_transitions_total", "Breaker state changes.", "breaker", "from", "to"),
		Fallbacks:   reg.NewCounterVec("fallback_responses_total", "Answers by route and source (primary, cache, degraded, default, none).", "route", "source"),
		Retries:     reg.NewCounterVec("retries_total", "Retry decisions by outcome.", "outcome"),
		Requests:    reg.NewCounterVec("http_requests_total", "HTTP responses by route and status code.", "route", "code"),
		Duration:    reg.NewHistogram("http_request_duration_seconds", "Latency seen by callers of this service, fallbacks included.", nil),
		Attempts:    reg.NewHistogram("downstream_attempt_duration_seconds", "Latency of each attempt to the dependency.", nil),
	}
	s := &Service{cfg: cfg, base: strings.TrimRight(u.String(), "/"), host: u.Host, client: client, logger: logger, metrics: m}

	bc := cfg.Breaker
	userHook := bc.OnEvent
	bc.OnEvent = func(e Event) {
		switch e.Kind {
		case EventTransition:
			m.Transitions.Inc(e.Breaker, e.From.String(), e.To.String())
			logger.Warn("breaker transition", "breaker", e.Breaker, "from", e.From.String(), "to", e.To.String(),
				"reason", e.Reason, "open_for_ms", e.OpenFor.Milliseconds(), "calls", e.Stats.Calls, "failures", e.Stats.Failures, "slow", e.Stats.Slow)
		default:
			m.Calls.Inc(e.Breaker, string(e.Kind))
			if e.Slow && e.Kind != EventLate {
				m.Slow.Inc(e.Breaker)
			}
		}
		if userHook != nil {
			userHook(e)
		}
	}
	s.group = NewGroup(bc, cfg.MaxBreakers, cfg.Seed)
	s.caller = &Caller{Breakers: s.group, Retry: cfg.Retry, Timeout: cfg.Timeout, Sleep: cfg.Sleep,
		OnRetry: func(o RetryOutcome) { m.Retries.Inc(string(o)) }}

	reg.NewGaugeFunc("circuit_breaker_state", "1 for the current state of each breaker, 0 for the others.", []string{"breaker", "state"}, func() map[string]float64 {
		out := map[string]float64{}
		for _, snap := range s.group.Snapshots() {
			for _, st := range AllStates {
				v := 0.0
				if snap.State == st {
					v = 1
				}
				out[JoinLabelValues(snap.Name, st.String())] = v
			}
		}
		return out
	})
	reg.NewGaugeFunc("circuit_breaker_failure_rate_percent", "Failure rate in the window (closed) or among probes (half-open).", []string{"breaker"}, func() map[string]float64 {
		out := map[string]float64{}
		for _, snap := range s.group.Snapshots() {
			out[JoinLabelValues(snap.Name)] = snap.FailureRatePct
		}
		return out
	})
	reg.NewGaugeFunc("downstream_inflight_requests", "Attempts to the dependency in flight (the goroutines a slow dependency would pile up).", nil, func() map[string]float64 {
		return map[string]float64{"": float64(m.inflight.Load())}
	})

	onAnswer := func(route string) func(string, Source) {
		return func(_ string, src Source) { m.Fallbacks.Inc(route, string(src)) }
	}
	s.price = &Fallback[Price]{Cache: NewStaleCache[Price](cfg.CacheMaxStale, 0, clock), OnAnswer: onAnswer("price")}
	s.stock = &Fallback[Stock]{
		Default: func(sku string) Stock {
			return Stock{SKU: sku, InStock: nil, Note: "stock unknown, confirmed at checkout"}
		},
		OnAnswer: onAnswer("stock"),
	}
	s.recs = &Fallback[Recs]{
		Cache: NewStaleCache[Recs](cfg.CacheMaxStale, 0, clock),
		Degraded: func(user string) (Recs, bool) {
			return Recs{User: user, Items: []string{"sku-1", "sku-2", "sku-3"}, Note: "popular items (personal recommendations unavailable)"}, true
		},
		OnAnswer: onAnswer("recs"),
	}
	return s, nil
}

// Metrics returns the service's metrics.
func (s *Service) Metrics() *ServiceMetrics { return s.metrics }

// Breakers returns the breaker group.
func (s *Service) Breakers() *Group { return s.group }

// Handler returns the HTTP handler.
func (s *Service) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /price/{sku}", func(w http.ResponseWriter, r *http.Request) {
		sku := r.PathValue("sku")
		serve(s, w, r, "price", s.price, sku, "/price/{sku}", "/price/"+url.PathEscape(sku))
	})
	mux.HandleFunc("GET /stock/{sku}", func(w http.ResponseWriter, r *http.Request) {
		sku := r.PathValue("sku")
		serve(s, w, r, "stock", s.stock, sku, "/stock/{sku}", "/stock/"+url.PathEscape(sku))
	})
	mux.HandleFunc("GET /recommendations/{user}", func(w http.ResponseWriter, r *http.Request) {
		user := r.PathValue("user")
		serve(s, w, r, "recs", s.recs, user, "/recs/{user}", "/recs/"+url.PathEscape(user))
	})
	mux.HandleFunc("GET /breakers", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(s.group.Snapshots())
	})
	mux.HandleFunc("GET /health", func(w http.ResponseWriter, _ *http.Request) {
		_, _ = io.WriteString(w, "ok\n")
	})
	mux.HandleFunc("GET /metrics", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "text/plain; version=0.0.4")
		s.metrics.Registry.WritePrometheus(w)
	})
	return mux
}

// call makes one logical downstream call (with retries) and decodes JSON into out.
// The breaker key uses the route template, never the raw path.
func (s *Service) call(ctx context.Context, route, path string, out any) (Result, error) {
	key := s.cfg.Scope.Key(s.host, http.MethodGet, route)
	return s.caller.Do(ctx, key, func(actx context.Context) error {
		req, err := http.NewRequestWithContext(actx, http.MethodGet, s.base+path, nil)
		if err != nil {
			return NotAFailure(err)
		}
		if id, ok := actx.Value(requestIDKey{}).(string); ok {
			req.Header.Set("X-Request-Id", id)
		}
		s.metrics.inflight.Add(1)
		start := time.Now()
		defer func() {
			s.metrics.inflight.Add(-1)
			s.metrics.Attempts.Observe(time.Since(start).Seconds())
		}()
		resp, err := s.client.Do(req)
		if err != nil {
			return err
		}
		defer resp.Body.Close()
		switch {
		case resp.StatusCode >= 200 && resp.StatusCode < 300:
			if err := json.NewDecoder(resp.Body).Decode(out); err != nil {
				return err
			}
			return nil
		case resp.StatusCode >= 500 || resp.StatusCode == http.StatusTooManyRequests:
			_, _ = io.Copy(io.Discard, resp.Body)
			return &StatusError{Code: resp.StatusCode}
		default:
			// 4xx: the dependency is healthy, the request was wrong.
			_, _ = io.Copy(io.Discard, resp.Body)
			return NotAFailure(&StatusError{Code: resp.StatusCode})
		}
	})
}

type requestIDKey struct{}

// maxIDBytes bounds what a client may put into a sku, a user or a request id:
// these are cache keys and log fields, and a request line may be 1 MB long.
const maxIDBytes = 128

// statusClientClosed is counted when the client left before the answer (the
// code nginx uses). It is not a 5xx: nobody received an error.
const statusClientClosed = 499

// validID refuses ids that are too long, and "." and "..": those would become
// a path such as /price/.., which servers and proxies clean to another route.
func validID(id string) bool {
	return len(id) <= maxIDBytes && id != "." && id != ".."
}

// serve is generic over the answer type, so it is a function, not a method.
func serve[T any](s *Service, w http.ResponseWriter, r *http.Request, route string, fb *Fallback[T], key, tmpl, path string) {
	start := time.Now()
	id := r.Header.Get("X-Request-Id")
	if id == "" || len(id) > maxIDBytes {
		id = fmt.Sprintf("cb-%08d", s.reqSeq.Add(1))
	}
	w.Header().Set("X-Request-Id", id)
	code := http.StatusOK
	var res Result
	var ans Answer[T]
	defer func() {
		if p := recover(); p != nil {
			// Without this the client would get a closed connection and the
			// metrics nothing. The breaker has already counted the failure.
			code = http.StatusInternalServerError
			s.logger.Error("panic in a request", "request_id", id, "route", route, "panic", fmt.Sprint(p), "stack", string(debug.Stack()))
			http.Error(w, "internal error", code)
		}
		d := time.Since(start)
		s.metrics.Requests.Inc(route, strconv.Itoa(code))
		s.metrics.Duration.Observe(d.Seconds())
		s.logger.Info("request", "request_id", id, "route", route, "id", key[:min(len(key), maxIDBytes)], "status", code, "source", string(ans.Source),
			"attempts", res.Attempts, "breaker_state", res.State.String(), "duration_ms", float64(d.Microseconds())/1000)
	}()
	if !validID(key) {
		code = http.StatusBadRequest
		http.Error(w, fmt.Sprintf("bad id: at most %d bytes, and not . or ..", maxIDBytes), code)
		return
	}
	ctx := context.WithValue(r.Context(), requestIDKey{}, id)
	var err error
	ans, err = fb.Get(ctx, key, func(ctx context.Context) (T, error) {
		var v T
		var cerr error
		res, cerr = s.call(ctx, tmpl, path, &v)
		return v, cerr
	})
	if r.Context().Err() != nil {
		code = statusClientClosed
		w.WriteHeader(code)
		return
	}
	w.Header().Set("X-Fallback", string(ans.Source))
	w.Header().Set("X-Breaker-State", res.State.String())
	w.Header().Set("X-Attempts", strconv.Itoa(res.Attempts))
	if err != nil {
		var se *StatusError
		var rej *RejectedError
		switch {
		case errors.As(err, &se) && se.Code < 500:
			code = se.Code
		case errors.As(err, &rej):
			code = http.StatusServiceUnavailable
			// At least 1: while half-open the wait is unknown, and 0 would
			// invite every rejected client back at once.
			w.Header().Set("Retry-After", strconv.Itoa(max(1, int(math.Ceil(rej.RetryAfter.Seconds())))))
		case errors.Is(err, context.DeadlineExceeded):
			code = http.StatusGatewayTimeout
		default:
			code = http.StatusBadGateway
		}
		http.Error(w, err.Error(), code)
		return
	}
	w.Header().Set("Content-Type", "application/json")
	body := map[string]any{"source": ans.Source, "value": ans.Value}
	if ans.Source == SourceCache {
		body["stale_seconds"] = math.Round(ans.Age.Seconds()*1000) / 1000
	}
	_ = json.NewEncoder(w).Encode(body)
}
