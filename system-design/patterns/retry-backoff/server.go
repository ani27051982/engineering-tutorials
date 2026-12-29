// The server half of the client/server pair: a small HTTP service with
// fault injection (503, 429, connection resets, slow answers, failing after
// the side effect), load shedding with Retry-After, idempotency keys,
// GET /health and GET /metrics. It also serves GET /call, which uses the
// retrying Client to call this same server, so one process shows both
// sides of every retry in its metrics and logs.
//
// Author: Animesh Kumar Dubey

package retry

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"net/url"
	"os"
	"path"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// Limits on what a client may send. Without them one client can take all the
// memory or hold a place in the server for as long as it likes.
const (
	maxBodyBytes       = 1 << 20          // a larger body gets 413
	defaultBodyTimeout = 10 * time.Second // a body still incomplete after this gets 408
	maxKeyBytes        = 255              // a longer Idempotency-Key gets 400
	maxCallAttempts    = 100              // GET /call: attempts
	maxCallMs          = 60_000           // GET /call: base_ms, cap_ms, timeout_ms
	maxSlowDelay       = time.Minute      // POST /admin/fault: delay
)

// ServerMetrics are the server-side metrics behind GET /metrics.
type ServerMetrics struct {
	// Requests counts the requests to /work and /orders, by route and code
	// (a reset connection is recorded as code "reset").
	Requests *CounterVec
	// RetriedRequests counts requests whose X-Retry-Attempt is above 1: the
	// load that retries add, as the server sees it.
	RetriedRequests *CounterVec
	// SideEffects counts orders actually created (POST /orders work done).
	SideEffects *CounterVec
	// Replays counts retries answered from the idempotency store.
	Replays *CounterVec
	// Duration is the server's own handling time.
	Duration *Histogram
}

// NewServerMetrics registers the server metrics in r, plus a gauge of
// in-flight requests read from inFlight at scrape time.
func NewServerMetrics(r *Registry, inFlight func() int64) *ServerMetrics {
	m := &ServerMetrics{
		Requests:        r.NewCounterVec("retry_server_requests_total", "Requests to /work and /orders, by route and code.", "route", "code"),
		RetriedRequests: r.NewCounterVec("retry_server_retried_requests_total", "Requests that were retries (X-Retry-Attempt above 1), by route.", "route"),
		SideEffects:     r.NewCounterVec("retry_server_side_effects_total", "Side effects performed (orders created), by route.", "route"),
		Replays:         r.NewCounterVec("retry_server_idempotent_replays_total", "Retries answered from the idempotency store, by route.", "route"),
		Duration:        r.NewHistogram("retry_server_request_duration_seconds", "Server handling time.", nil),
	}
	if inFlight != nil {
		r.NewGaugeFunc("retry_server_in_flight_requests", "Requests being handled right now.", nil, func() map[string]float64 {
			return map[string]float64{JoinLabelValues(): float64(inFlight())}
		})
	}
	return m
}

// Fault describes injected failures for /work and /orders.
type Fault struct {
	// Mode: an error status ("503", "429", "500"...), "reset" (close the
	// connection without an answer), "slow" (wait Delay, then answer 200) or "after-commit" (do
	// the work, then answer 503: the reply is lost, the effect is not).
	Mode string
	// Which requests fail: the next Count requests, requests during For
	// from now, or every Every-th request. Zero values mean "not used"; with
	// none set, every request fails until Clear.
	Count int
	For   time.Duration
	Every int
	// RetryAfter adds Retry-After: seconds to 503 and 429 answers.
	RetryAfter int
	// Pushback adds X-Retry-Pushback-Ms: -1 ("do not retry").
	Pushback bool
	// Delay is the wait for "slow".
	Delay time.Duration
	// FirstTriesOnly fails only first attempts (X-Retry-Attempt 1 or
	// absent), so every retry succeeds: the load test uses it to check the
	// counts exactly.
	FirstTriesOnly bool
}

// ServerConfig configures a Server.
type ServerConfig struct {
	// Capacity is the most requests handled at once; above it the server
	// sheds with 503 and Retry-After: 1 (0: no limit).
	Capacity int
	Registry *Registry    // nil: a new one
	Logger   *slog.Logger // nil: no logs
	Now      func() time.Time
	// BodyTimeout is how long a request body may take to arrive (0: 10 s).
	// An unfinished upload holds one of the Capacity places until then.
	BodyTimeout time.Duration
	// Front, when set, serves GET /call: a retrying client that calls
	// FrontTarget (normally this server's own address).
	Front       *Client
	FrontTarget string
}

// Server is the demo service.
type Server struct {
	cfg      ServerConfig
	Registry *Registry
	Metrics  *ServerMetrics
	idem     *IdempotencyStore
	inFlight atomic.Int64
	seq      atomic.Int64
	orders   atomic.Int64

	mu       sync.Mutex
	fault    *Fault
	until    time.Time
	left     int
	counter  int
	targetMu sync.RWMutex
}

// NewServer creates a server.
func NewServer(cfg ServerConfig) *Server {
	if cfg.Registry == nil {
		cfg.Registry = NewRegistry()
	}
	if cfg.Now == nil {
		cfg.Now = time.Now
	}
	if cfg.BodyTimeout <= 0 {
		cfg.BodyTimeout = defaultBodyTimeout
	}
	s := &Server{cfg: cfg, Registry: cfg.Registry, idem: NewIdempotencyStore()}
	s.idem.Now = cfg.Now
	s.Metrics = NewServerMetrics(cfg.Registry, s.inFlight.Load)
	return s
}

// SetFrontTarget sets the base URL /call sends to (useful when the server
// listens on port 0 and learns its address only after starting).
func (s *Server) SetFrontTarget(base string) {
	s.targetMu.Lock()
	s.cfg.FrontTarget = base
	s.targetMu.Unlock()
}

// Inject installs a fault (replacing any previous one).
func (s *Server) Inject(f Fault) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.fault, s.left, s.counter = &f, f.Count, 0
	s.until = time.Time{}
	if f.For > 0 {
		s.until = s.cfg.Now().Add(f.For)
	}
}

// Clear removes the fault.
func (s *Server) Clear() {
	s.mu.Lock()
	s.fault = nil
	s.mu.Unlock()
}

// Orders returns how many orders were created (side effects).
func (s *Server) Orders() int64 { return s.orders.Load() }

// activeFault returns the fault for this request, if it fails.
func (s *Server) activeFault(r *http.Request) *Fault {
	s.mu.Lock()
	defer s.mu.Unlock()
	f := s.fault
	if f == nil {
		return nil
	}
	if a, _ := strconv.Atoi(r.Header.Get(AttemptHeader)); f.FirstTriesOnly && a > 1 {
		return nil
	}
	s.counter++
	switch {
	case f.Count > 0:
		if s.left <= 0 {
			return nil
		}
		s.left--
	case f.For > 0:
		if !s.cfg.Now().Before(s.until) {
			return nil
		}
	case f.Every > 0:
		if s.counter%f.Every != 0 {
			return nil
		}
	}
	return f
}

// Handler returns the HTTP routes.
func (s *Server) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /health", func(w http.ResponseWriter, _ *http.Request) {
		writeJSON(w, http.StatusOK, map[string]any{"status": "ok"})
	})
	mux.HandleFunc("GET /metrics", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "text/plain; version=0.0.4; charset=utf-8")
		s.Registry.WritePrometheus(w)
	})
	mux.HandleFunc("GET /work", s.instrument("/work", s.work))
	mux.HandleFunc("POST /orders", s.instrument("/orders", s.createOrder))
	mux.HandleFunc("POST /admin/fault", s.adminFault)
	mux.HandleFunc("POST /admin/clear", func(w http.ResponseWriter, _ *http.Request) {
		s.Clear()
		writeJSON(w, http.StatusOK, map[string]any{"fault": nil})
	})
	mux.HandleFunc("GET /call", s.call)
	return s.guard(mux)
}

// guard bounds the time a request body may take to arrive and turns a panic
// in a handler into a logged 500 instead of a closed connection. The limit
// is set here and not with http.Server.ReadTimeout, so that it holds in
// every server that this handler runs in, those of the tests included.
func (s *Server) guard(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.ContentLength != 0 {
			_ = http.NewResponseController(w).SetReadDeadline(time.Now().Add(s.cfg.BodyTimeout))
		}
		sw := &statusWriter{ResponseWriter: w}
		defer func() {
			p := recover()
			if p == nil {
				return
			}
			if p == http.ErrAbortHandler || sw.wrote {
				panic(p) // too late for an answer: net/http closes the connection
			}
			if s.cfg.Logger != nil {
				s.cfg.Logger.Error("panic", "request_id", r.Header.Get(RequestIDHeader), "method", r.Method, "path", r.URL.Path, "panic", fmt.Sprint(p))
			}
			writeJSON(sw, http.StatusInternalServerError, map[string]any{"error": "internal error"})
		}()
		next.ServeHTTP(sw, r)
	})
}

// statusWriter remembers the status code (a local per request, never
// shared state).
type statusWriter struct {
	http.ResponseWriter
	code  int
	wrote bool
}

func (w *statusWriter) WriteHeader(code int) {
	w.code, w.wrote = code, true
	w.ResponseWriter.WriteHeader(code)
}

func (w *statusWriter) Unwrap() http.ResponseWriter { return w.ResponseWriter }

func (s *Server) instrument(route string, h func(w *statusWriter, r *http.Request)) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		start := s.cfg.Now()
		n := s.inFlight.Add(1)
		defer s.inFlight.Add(-1)
		if a, _ := strconv.Atoi(r.Header.Get(AttemptHeader)); a > 1 {
			s.Metrics.RetriedRequests.Inc(route)
		}
		sw := &statusWriter{ResponseWriter: w, code: http.StatusOK}
		if s.cfg.Capacity > 0 && n > int64(s.cfg.Capacity) {
			sw.Header().Set("Retry-After", "1")
			writeJSON(sw, http.StatusServiceUnavailable, map[string]any{"error": "overloaded"})
		} else {
			h(sw, r)
		}
		code := strconv.Itoa(sw.code)
		if sw.code == 0 {
			code = "reset"
		}
		s.Metrics.Requests.Inc(route, code)
		took := s.cfg.Now().Sub(start)
		s.Metrics.Duration.Observe(took.Seconds())
		if s.cfg.Logger != nil {
			s.cfg.Logger.Info("served", "request_id", r.Header.Get(RequestIDHeader), "attempt", r.Header.Get(AttemptHeader),
				"method", r.Method, "route", route, "code", code, "duration_ms", float64(took.Microseconds())/1000)
		}
	}
}

// fail answers with the fault and reports whether it did (false for
// "slow", which only delays, and "after-commit", which the caller handles).
func (s *Server) fail(w *statusWriter, r *http.Request, f *Fault) bool {
	switch f.Mode {
	case "slow":
		t := time.NewTimer(f.Delay)
		defer t.Stop()
		select {
		case <-t.C:
		case <-r.Context().Done():
		}
		return false
	case "after-commit":
		return false
	case "reset":
		w.code = 0
		if conn, _, err := http.NewResponseController(w).Hijack(); err == nil {
			conn.Close()
			return true
		}
		panic(http.ErrAbortHandler) // closes the connection without a reply
	}
	code, err := strconv.Atoi(f.Mode)
	if err != nil || code < 400 || code > 599 {
		code = http.StatusServiceUnavailable
	}
	if f.RetryAfter > 0 {
		w.Header().Set("Retry-After", strconv.Itoa(f.RetryAfter))
	}
	if f.Pushback {
		w.Header().Set(PushbackHeader, "-1")
	}
	writeJSON(w, code, map[string]any{"error": "injected " + f.Mode})
	return true
}

func (s *Server) work(w *statusWriter, r *http.Request) {
	if f := s.activeFault(r); f != nil && s.fail(w, r, f) {
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "n": s.seq.Add(1)})
}

// createOrder is the non-idempotent operation: every run creates an
// order. With an Idempotency-Key, a retry gets the first answer back.
func (s *Server) createOrder(w *statusWriter, r *http.Request) {
	body, ok := readBody(w, r)
	if !ok {
		return
	}
	key := r.Header.Get(IdempotencyKeyHeader)
	if len(key) > maxKeyBytes {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": fmt.Sprintf("Idempotency-Key is longer than %d bytes", maxKeyBytes)})
		return
	}
	f := s.activeFault(r)
	if f != nil && s.fail(w, r, f) {
		return
	}
	doWork := func() StoredResponse {
		id := s.orders.Add(1)
		s.Metrics.SideEffects.Inc("/orders")
		return StoredResponse{Status: http.StatusCreated, Body: fmt.Sprintf(`{"order_id":%d}`, id)}
	}
	var resp StoredResponse
	if key != "" {
		var replayed bool
		var err error
		resp, replayed, err = s.idem.Do(key, body, doWork)
		if errors.Is(err, ErrStoreFull) {
			// Nothing was done. Keys leave the store after hours, so the wait
			// is one that most callers do not have.
			w.Header().Set("Retry-After", "60")
			writeJSON(w, http.StatusServiceUnavailable, map[string]any{"error": err.Error()})
			return
		}
		if err != nil {
			writeJSON(w, http.StatusUnprocessableEntity, map[string]any{"error": err.Error()})
			return
		}
		if replayed {
			s.Metrics.Replays.Inc("/orders")
			w.Header().Set("Idempotent-Replayed", "true")
		}
	} else {
		resp = doWork()
	}
	if f != nil && f.Mode == "after-commit" {
		// The order exists, but the client never hears about it.
		writeJSON(w, http.StatusServiceUnavailable, map[string]any{"error": "injected after-commit"})
		return
	}
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(resp.Status)
	_, _ = io.WriteString(w, resp.Body+"\n")
}

// readBody reads the whole request body, or answers with an error and
// reports false. A body that was cut short must never be handled as if it
// were the whole one: the order would be wrong, and the client's retry with
// the same key would be refused as "a different request".
func readBody(w *statusWriter, r *http.Request) ([]byte, bool) {
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, maxBodyBytes))
	if err == nil {
		// Complete: lift guard's deadline before the work starts.
		_ = http.NewResponseController(w).SetReadDeadline(time.Time{})
		return body, true
	}
	code, msg := http.StatusBadRequest, "the request body is incomplete"
	var tooLarge *http.MaxBytesError
	switch {
	case errors.As(err, &tooLarge):
		code, msg = http.StatusRequestEntityTooLarge, fmt.Sprintf("the request body is larger than %d bytes", maxBodyBytes)
	case errors.Is(err, os.ErrDeadlineExceeded):
		code, msg = http.StatusRequestTimeout, "the request body took too long"
	}
	w.Header().Set("Connection", "close") // the rest of the body is still in the connection
	writeJSON(w, code, map[string]any{"error": msg})
	return nil, false
}

// validMode reports whether POST /admin/fault accepts a mode: an error
// status from 400 to 599, reset, slow or after-commit.
func validMode(mode string) bool {
	switch mode {
	case "reset", "slow", "after-commit":
		return true
	}
	code, err := strconv.Atoi(mode)
	return err == nil && len(mode) == 3 && code >= 400 && code <= 599
}

// adminFault installs a fault from query parameters:
// mode, count, for (a Go duration), every, retry_after, pushback, delay,
// first_tries_only.
func (s *Server) adminFault(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	f := Fault{Mode: q.Get("mode")}
	if f.Mode == "" {
		f.Mode = "503"
	}
	var err error
	atoi := func(name string) int {
		if v := q.Get(name); v != "" && err == nil {
			var n int
			if n, err = strconv.Atoi(v); err == nil && n < 0 {
				err = fmt.Errorf("%s must not be negative", name)
			}
			return n
		}
		return 0
	}
	dur := func(name string) time.Duration {
		if v := q.Get(name); v != "" && err == nil {
			var d time.Duration
			if d, err = time.ParseDuration(v); err == nil && d < 0 {
				err = fmt.Errorf("%s must not be negative", name)
			}
			return d
		}
		return 0
	}
	f.Count, f.Every, f.RetryAfter = atoi("count"), atoi("every"), atoi("retry_after")
	f.For, f.Delay = dur("for"), dur("delay")
	f.Pushback = q.Get("pushback") == "1" || q.Get("pushback") == "true"
	f.FirstTriesOnly = q.Get("first_tries_only") == "1" || q.Get("first_tries_only") == "true"
	switch {
	case err != nil:
	case !validMode(f.Mode):
		err = errors.New("mode must be a status from 400 to 599, reset, slow or after-commit")
	case f.Delay > maxSlowDelay:
		err = fmt.Errorf("delay must be at most %v", maxSlowDelay)
	}
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
		return
	}
	s.Inject(f)
	writeJSON(w, http.StatusOK, map[string]any{"fault": f.Mode, "count": f.Count, "for": f.For.String(),
		"every": f.Every, "retry_after": f.RetryAfter, "pushback": f.Pushback})
}

// call is the client half: GET /call?path=/work&method=GET&policy=full-jitter
// &attempts=4&base_ms=50&cap_ms=1000&timeout_ms=5000&key=...
func (s *Server) call(w http.ResponseWriter, r *http.Request) {
	if s.cfg.Front == nil {
		writeJSON(w, http.StatusNotFound, map[string]any{"error": "no client configured"})
		return
	}
	q := r.URL.Query()
	var bad error
	num := func(name string, def, lo, hi int) int {
		v := q.Get(name)
		if v == "" {
			return def
		}
		n, err := strconv.Atoi(v)
		if (err != nil || n < lo || n > hi) && bad == nil {
			bad = fmt.Errorf("%s must be a number from %d to %d", name, lo, hi)
		}
		return n
	}
	attempts, timeout := num("attempts", 4, 1, maxCallAttempts), num("timeout_ms", 5000, 0, maxCallMs)
	baseMs, capMs := num("base_ms", 50, 0, maxCallMs), num("cap_ms", 1000, 0, maxCallMs)
	if bad != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": bad.Error()})
		return
	}
	name := q.Get("policy")
	if name == "" {
		name = "full-jitter"
	}
	b, ok := BackoffByName(name, time.Duration(baseMs)*time.Millisecond, time.Duration(capMs)*time.Millisecond)
	if !ok {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "unknown policy " + name})
		return
	}
	base := s.cfg.Front.Policy
	if base == nil {
		base = &Policy{}
	}
	p := *base
	p.Backoff, p.MaxAttempts = b, attempts
	s.targetMu.RLock()
	target := s.cfg.FrontTarget
	s.targetMu.RUnlock()
	to := q.Get("path")
	if to == "" {
		to = "/work"
	}
	if !strings.HasPrefix(to, "/") || reachesCall(target+to) {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "path must start with / and not be /call"})
		return
	}
	method := strings.ToUpper(q.Get("method"))
	if method == "" {
		method = http.MethodGet
	}
	h := http.Header{}
	if key := q.Get("key"); key != "" {
		h.Set(IdempotencyKeyHeader, key)
	}
	if id := r.Header.Get(RequestIDHeader); id != "" {
		h.Set(RequestIDHeader, id)
	}
	ctx, cancel := context.WithTimeout(r.Context(), time.Duration(timeout)*time.Millisecond)
	defer cancel()
	var body []byte
	if method != http.MethodGet && method != http.MethodHead {
		body = []byte(`{"item":"book"}`)
	}
	resp, err := s.cfg.Front.Do(ctx, &p, method, target+to, body, h)
	delays := make([]float64, len(resp.Result.Delays))
	for i, d := range resp.Result.Delays {
		delays[i] = float64(d.Microseconds()) / 1000
	}
	verdicts := make([]string, len(resp.Result.Verdicts))
	for i, v := range resp.Result.Verdicts {
		verdicts[i] = v.Reason
	}
	out := map[string]any{"request_id": resp.RequestID, "policy": name, "attempts": resp.Result.Attempts,
		"retries": resp.Result.Retries(), "delays_ms": delays, "verdicts": verdicts, "outcome": resp.Result.StopReason,
		"upstream_status": resp.Status}
	if err != nil {
		out["error"] = err.Error()
	}
	if len(resp.Body) > 0 && json.Valid(resp.Body) {
		out["upstream_body"] = json.RawMessage(resp.Body)
	}
	code := http.StatusOK
	if resp.Result.StopReason != StopOK {
		code = http.StatusBadGateway
	}
	writeJSON(w, code, out)
}

// reachesCall reports whether a URL leads to GET /call again, in any
// spelling: //call, /x/../call and /%63all all do.
func reachesCall(target string) bool {
	u, err := url.Parse(target)
	return err != nil || path.Clean("/"+u.Path) == "/call"
}

// LayerHandler is one service in a call chain: it handles a request by
// calling next with its own retrying client. An answer that no retry changes
// (a 400, a 404, a 500) is passed on as it is. When the layer gives up on a
// transient failure it answers 503, and with pushback it adds X-Retry-Pushback-Ms: -1 so the layers
// above do not retry what it already retried (the Google SRE book's
// "overloaded; don't retry" answer).
func LayerHandler(c *Client, next string, pushback bool) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		h := http.Header{}
		h.Set(RequestIDHeader, r.Header.Get(RequestIDHeader))
		resp, err := c.Do(r.Context(), nil, http.MethodGet, next, nil, h)
		if err == nil && resp.Status < 400 {
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write(resp.Body)
			return
		}
		if finalAnswer(resp.Result) {
			w.WriteHeader(resp.Status)
			_, _ = w.Write(resp.Body)
			return
		}
		if pushback {
			w.Header().Set(PushbackHeader, "-1")
		}
		w.WriteHeader(http.StatusServiceUnavailable)
	})
}

func writeJSON(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}
