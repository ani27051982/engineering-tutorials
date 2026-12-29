// The HTTP API of the platform: customer app (search, menu, quote, order,
// tracking, cancel), restaurant tablet, rider app, health and metrics.
// Every request gets a request id (X-Request-Id, generated if absent), a
// priority class for load shedding, a latency observation per route and one
// JSON log line.
//
// There is no sign-in: the customer, restaurant and rider ids in the path and
// the body are believed. A real API takes them from a verified token at the
// gateway, because order ids are easy to guess.
//
// A request body is read before the request takes a slot of the node, with a
// size limit and a deadline, so a client that sends slowly holds up nobody.
//
// Author: Animesh Kumar Dubey

package delivery

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"path"
	"runtime/debug"
	"strconv"
	"sync"
	"sync/atomic"
	"time"
)

// Limits on what one request may bring.
const (
	maxBody     = 64 << 10
	maxHeader   = 16 << 10
	maxIDLen    = 128 // request id, customer id, idempotency key
	maxQueryLen = 200 // search words
)

// ServiceConfig builds the HTTP service.
type ServiceConfig struct {
	Platform    *Platform
	Clock       Clock
	Logger      *slog.Logger
	ShedLimit   int           // concurrent requests per node (default 256)
	NoShedding  bool          // admit everything (baseline)
	TrackRate   float64       // tracking requests per second per customer (default 1)
	TrackBurst  float64       // default 5
	MaxLongPoll time.Duration // default 25 s
	MaxWaiting  int           // long-polls waiting at once on this node (default 10,000)
	BodyTimeout time.Duration // how long a request body may take to arrive (default 10 s)
	MenuDelay   time.Duration // simulated database time of a menu load
}

// Service is the API node.
type Service struct {
	P      *Platform
	M      *Metrics
	Shed   *Shedder
	track  *TokenBucket
	log    *slog.Logger
	clock  Clock
	cfg    ServiceConfig
	reqSeq atomic.Int64

	waiting  atomic.Int64 // long-polls waiting now
	stopping chan struct{}
	stopOnce sync.Once
}

// NewService creates the API node. If cfg.Platform is nil a platform with
// the default cities is built (with metrics).
func NewService(cfg ServiceConfig) *Service {
	clock := clockOrReal(cfg.Clock)
	if cfg.Logger == nil {
		cfg.Logger = slog.New(slog.NewJSONHandler(io.Discard, nil))
	}
	p := cfg.Platform
	if p == nil {
		p = NewPlatform(PlatformConfig{Engine: DefaultEngineConfig(), Cache: DefaultCacheConfig(), Clock: clock,
			Metrics: NewMetrics(), Logger: cfg.Logger})
		for _, c := range DefaultCities() {
			p.LaunchCity(c)
		}
	}
	if p.Metrics == nil {
		panic("delivery: the platform needs metrics for the service")
	}
	if cfg.ShedLimit == 0 {
		cfg.ShedLimit = 256
	}
	if cfg.TrackRate == 0 {
		cfg.TrackRate, cfg.TrackBurst = 1, 5
	}
	if cfg.MaxLongPoll == 0 {
		cfg.MaxLongPoll = 25 * time.Second
	}
	if cfg.MaxWaiting == 0 {
		cfg.MaxWaiting = 10000
	}
	if cfg.BodyTimeout == 0 {
		cfg.BodyTimeout = 10 * time.Second
	}
	s := &Service{P: p, M: p.Metrics, Shed: NewShedder(cfg.ShedLimit, !cfg.NoShedding, clock),
		track: NewTokenBucket(cfg.TrackRate, cfg.TrackBurst, clock), log: cfg.Logger, clock: clock, cfg: cfg,
		stopping: make(chan struct{})}
	s.registerGauges()
	return s
}

func (s *Service) registerGauges() {
	r := s.M.Reg
	perCity := func(f func(e *Engine) float64) func() map[string]float64 {
		return func() map[string]float64 {
			out := map[string]float64{}
			for _, c := range s.P.Codes() {
				if e, err := s.P.Engine(c); err == nil {
					out[JoinLabelValues(c)] = f(e)
				}
			}
			return out
		}
	}
	r.NewGaugeFunc("orders_per_minute", "Orders placed in the last 60 seconds.", []string{"city"},
		perCity(func(e *Engine) float64 { return float64(e.OrdersLastMinute()) }))
	r.NewGaugeFunc("riders_online", "Riders with a recent position or an assigned order.", []string{"city"},
		perCity(func(e *Engine) float64 { on, _ := e.RiderCounts(); return float64(on) }))
	r.NewGaugeFunc("rider_utilisation", "Share of online riders with an assigned order.", []string{"city"},
		perCity(func(e *Engine) float64 {
			on, busy := e.RiderCounts()
			if on == 0 {
				return 0
			}
			return round2(float64(busy) / float64(on))
		}))
	r.NewGaugeFunc("outbox_backlog", "Outbox events not yet published.", []string{"city"},
		perCity(func(e *Engine) float64 { return float64(e.Outbox.Backlog()) }))
	r.NewGaugeFunc("eta_bias_minutes", "Mean of (actual - promised) delivery minutes; positive means late.", []string{"city"},
		perCity(func(e *Engine) float64 { return e.Calib.Stats().BiasMin }))
	r.NewGaugeFunc("payment_breaker_open", "1 while the payment circuit breaker is open.", []string{"city"},
		perCity(func(e *Engine) float64 {
			if e.Pay.BreakerState(s.clock.Now()) == "open" {
				return 1
			}
			return 0
		}))
	r.NewGaugeFunc("orders_in_flight", "Non-terminal orders by state.", []string{"city", "state"}, func() map[string]float64 {
		out := map[string]float64{}
		for _, c := range s.P.Codes() {
			if e, err := s.P.Engine(c); err == nil {
				for st, n := range e.InFlight() {
					out[JoinLabelValues(c, string(st))] = float64(n)
				}
			}
		}
		return out
	})
	r.NewGaugeFunc("http_in_flight", "Requests being served by this node (waiting long-polls not counted).", nil, func() map[string]float64 {
		return map[string]float64{"": float64(s.Shed.InFlight())}
	})
	r.NewGaugeFunc("long_polls_waiting", "Tracking requests waiting for a change of their order.", nil, func() map[string]float64 {
		return map[string]float64{"": float64(s.waiting.Load())}
	})
}

// Run ticks the platform (payments, timeouts, dispatch, outbox) until ctx ends.
func (s *Service) Run(ctx context.Context, every time.Duration) {
	t := time.NewTicker(every)
	defer t.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-t.C:
			s.P.Tick()
		}
	}
}

// HTTPServer returns the server to run the API with: every phase of a
// connection has a time limit, and Shutdown answers the waiting long-polls at
// once instead of sitting out their 25 s.
func (s *Service) HTTPServer() *http.Server {
	srv := &http.Server{Handler: s.Handler(), ReadHeaderTimeout: 5 * time.Second, IdleTimeout: 90 * time.Second,
		WriteTimeout: s.cfg.BodyTimeout + s.cfg.MaxLongPoll + 10*time.Second, MaxHeaderBytes: maxHeader}
	srv.RegisterOnShutdown(func() { s.stopOnce.Do(func() { close(s.stopping) }) })
	return srv
}

type ctxKey struct{}
type slotKey struct{}

// slot is a request's place under the node's concurrency limit. Only the
// request's own goroutine uses it.
type slot struct {
	shed *Shedder
	held bool
}

// release gives the place back, once.
func (sl *slot) release() {
	if sl.held {
		sl.held = false
		sl.shed.Done()
	}
}

// RequestID returns the request id of a request context.
func RequestID(ctx context.Context) string {
	v, _ := ctx.Value(ctxKey{}).(string)
	return v
}

type recorder struct {
	http.ResponseWriter
	code  int
	wrote bool
}

func (r *recorder) WriteHeader(c int) {
	r.code, r.wrote = c, true
	r.ResponseWriter.WriteHeader(c)
}

// Handler returns the HTTP routes. Requests for anything else go through the
// same wrapper under the one route label "other", so they are logged and
// counted too and cannot add metric series.
func (s *Service) Handler() http.Handler {
	mux := http.NewServeMux()
	h := func(pattern, route string, class Class, f http.HandlerFunc) {
		mux.Handle(pattern, s.wrap(route, class, f))
	}
	h("GET /health", "health", "", s.health)
	h("GET /metrics", "metrics", "", s.metrics)
	h("GET /v1/partitions", "partitions", Normal, s.partitions)
	h("GET /v1/restaurants/search", "search", Normal, s.search)
	h("GET /v1/restaurants/{id}/menu", "menu", Normal, s.menu)
	h("POST /v1/quote", "quote", Normal, s.quote)
	h("POST /v1/orders", "place_order", Critical, s.placeOrder)
	h("GET /v1/orders/{id}", "get_order", Normal, s.getOrder)
	h("GET /v1/orders/{id}/track", "track", Normal, s.trackOrder)
	h("POST /v1/orders/{id}/cancel", "cancel_order", Critical, s.cancelOrder)
	h("GET /v1/restaurants/{id}/orders", "tablet_orders", Critical, s.tabletOrders)
	h("POST /v1/restaurants/{id}/orders/{oid}/{action}", "tablet_action", Critical, s.tabletAction)
	h("POST /v1/riders/{id}/location", "rider_location", Critical, s.riderLocation)
	h("GET /v1/riders/{id}/assignments", "rider_assignments", Critical, s.riderAssignments)
	h("POST /v1/riders/{id}/orders/{oid}/{action}", "rider_action", Critical, s.riderAction)
	h("GET /v1/recommendations", "recommendations", Optional, s.recommendations)
	other := s.wrap("other", "", func(w http.ResponseWriter, r *http.Request) { s.unknown(mux, w, r) })
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if _, pattern := mux.Handler(r); pattern == "" || path.Clean(r.URL.Path) != r.URL.Path {
			other.ServeHTTP(w, r)
			return
		}
		mux.ServeHTTP(w, r)
	})
}

// headerOnly is a ResponseWriter that keeps the status and drops the body.
type headerOnly struct {
	h    http.Header
	code int
}

func (w *headerOnly) Header() http.Header         { return w.h }
func (w *headerOnly) Write(b []byte) (int, error) { return len(b), nil }
func (w *headerOnly) WriteHeader(c int)           { w.code = c }

// unknown answers a path or method that has no route. It asks the mux which
// of the two it is. The probe runs only the mux's own error answer: a path
// like /v1/orders/a%2F%2Fb matches a route, and its handler must not run here.
func (s *Service) unknown(mux *http.ServeMux, w http.ResponseWriter, r *http.Request) {
	probe := &headerOnly{h: http.Header{}}
	if h, pattern := mux.Handler(r); pattern == "" {
		h.ServeHTTP(probe, r)
	}
	if probe.code == http.StatusMethodNotAllowed {
		w.Header().Set("Allow", probe.h.Get("Allow"))
		writeJSON(w, probe.code, map[string]string{"error": "method not allowed", "code": "method_not_allowed"})
		return
	}
	writeErr(w, ErrNotFound)
}

// readBody takes the whole body off the connection. The deadline ends with
// it, so it cannot cut a long-poll short.
func (s *Service) readBody(w http.ResponseWriter, r *http.Request) (status int, code, msg string) {
	if r.Body == nil || r.Body == http.NoBody {
		return 0, "", ""
	}
	conn := http.NewResponseController(w)
	_ = conn.SetReadDeadline(time.Now().Add(s.cfg.BodyTimeout)) // not supported by test recorders
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, maxBody))
	if err == nil {
		_ = conn.SetReadDeadline(time.Time{})
		r.Body, r.ContentLength = io.NopCloser(bytes.NewReader(body)), int64(len(body))
		return 0, "", ""
	}
	w.Header().Set("Connection", "close")
	var big *http.MaxBytesError
	var ne net.Error
	switch {
	case errors.As(err, &big):
		return http.StatusRequestEntityTooLarge, "body_too_large", fmt.Sprintf("the body is larger than %d bytes", maxBody)
	case errors.As(err, &ne) && ne.Timeout():
		return http.StatusRequestTimeout, "body_timeout", "the body did not arrive in time"
	}
	return http.StatusBadRequest, "bad_request", "the body was cut short"
}

func (s *Service) wrap(route string, class Class, f http.HandlerFunc) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		start := time.Now()
		id := r.Header.Get("X-Request-Id")
		if id == "" || len(id) > maxIDLen {
			id = fmt.Sprintf("req-%07d", s.reqSeq.Add(1))
		}
		w.Header().Set("X-Request-Id", id)
		rec := &recorder{ResponseWriter: w, code: 200}
		if status, code, msg := s.readBody(w, r); status != 0 {
			writeJSON(rec, status, map[string]string{"error": msg, "code": code})
			s.finish(rec, r, route, id, start)
			return
		}
		sl := &slot{shed: s.Shed}
		if class != "" {
			if !s.Shed.Admit(class) {
				s.M.Shed.Inc(string(class))
				rec.Header().Set("X-Shed-Reason", string(class))
				rec.Header().Set("Retry-After", "2")
				writeJSON(rec, http.StatusServiceUnavailable, map[string]string{"error": "overloaded, try again", "code": "shed"})
				s.finish(rec, r, route, id, start)
				return
			}
			sl.held = true
		}
		defer func() {
			sl.release() // also after a panic, or the node would lose the slot for ever
			if p := recover(); p != nil {
				s.log.Error("panic", "request_id", id, "route", route, "panic", fmt.Sprint(p), "stack", string(debug.Stack()))
				half := rec.wrote
				if !half {
					writeErr(rec, errInternal)
				}
				s.finish(rec, r, route, id, start)
				if half {
					panic(http.ErrAbortHandler) // part of an answer went out: close the connection
				}
			}
		}()
		ctx := context.WithValue(context.WithValue(r.Context(), ctxKey{}, id), slotKey{}, sl)
		f(rec, r.WithContext(ctx))
		s.finish(rec, r, route, id, start)
	})
}

var errInternal = errors.New("internal error")

func (s *Service) finish(rec *recorder, r *http.Request, route, id string, start time.Time) {
	d := time.Since(start)
	s.M.HTTPRequests.Inc(route, strconv.Itoa(rec.code))
	s.M.HTTPLatency.With(route).Observe(d.Seconds())
	s.log.Info("request", "request_id", id, "method", r.Method, "path", r.URL.Path, "route", route,
		"status", rec.code, "duration_ms", float64(d.Microseconds())/1000)
}

func writeJSON(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}

// errorCode maps an error to an HTTP status and a stable error code.
func errorCode(err error) (int, string) {
	switch {
	case errors.Is(err, ErrNotFound):
		return http.StatusNotFound, "not_found"
	case errors.Is(err, ErrSoldOut):
		return http.StatusConflict, "sold_out"
	case errors.Is(err, ErrCouponExhausted):
		return http.StatusConflict, "coupon_exhausted"
	case errors.Is(err, ErrCouponUsed):
		return http.StatusConflict, "coupon_already_used"
	case errors.Is(err, ErrPriceChanged):
		return http.StatusConflict, "price_changed"
	case errors.Is(err, ErrKeyReused):
		return http.StatusUnprocessableEntity, "idempotency_key_reused"
	case errors.Is(err, ErrBadLocation):
		return http.StatusBadRequest, "bad_request"
	case errors.Is(err, ErrCouponMinOrder), errors.Is(err, ErrCouponUnknown):
		return http.StatusUnprocessableEntity, "coupon_invalid"
	case errors.Is(err, ErrClosed):
		return http.StatusUnprocessableEntity, "closed"
	case errors.Is(err, ErrBadCart):
		return http.StatusUnprocessableEntity, "invalid_cart"
	case errors.Is(err, ErrNotServiceable):
		return http.StatusUnprocessableEntity, "not_serviceable"
	case errors.Is(err, ErrWrongCity):
		return http.StatusUnprocessableEntity, "wrong_city"
	case errors.Is(err, ErrWrongActor):
		return http.StatusForbidden, "wrong_actor"
	case errors.Is(err, ErrNotPaid):
		return http.StatusConflict, "payment_pending"
	case errors.Is(err, ErrAcceptTimedOut):
		return http.StatusConflict, "accept_timed_out"
	case errors.Is(err, ErrTooLate), errors.Is(err, ErrIllegalTransition):
		return http.StatusConflict, "invalid_state"
	case errors.Is(err, ErrRegionDown):
		return http.StatusServiceUnavailable, "region_unavailable"
	}
	return http.StatusInternalServerError, "internal"
}

func writeErr(w http.ResponseWriter, err error) {
	code, c := errorCode(err)
	writeJSON(w, code, map[string]string{"error": err.Error(), "code": c})
}

func badRequest(w http.ResponseWriter, msg string) {
	writeJSON(w, http.StatusBadRequest, map[string]string{"error": msg, "code": "bad_request"})
}

func decode(r *http.Request, v any) error {
	dec := json.NewDecoder(r.Body)
	dec.DisallowUnknownFields()
	if err := dec.Decode(v); err != nil {
		return err
	}
	if _, err := dec.Token(); err != io.EOF {
		return errors.New("something follows the JSON value")
	}
	return nil
}

func (s *Service) health(w http.ResponseWriter, _ *http.Request) {
	writeJSON(w, 200, map[string]any{"status": "ok", "cities": s.P.Codes()})
}

func (s *Service) metrics(w http.ResponseWriter, _ *http.Request) {
	w.Header().Set("Content-Type", "text/plain; version=0.0.4")
	s.M.Reg.WritePrometheus(w)
}

func (s *Service) partitions(w http.ResponseWriter, _ *http.Request) {
	writeJSON(w, 200, map[string]any{"partitions": s.P.Partitions()})
}

// place reads lat and lng, or answers 400.
func place(w http.ResponseWriter, r *http.Request) (Point, bool) {
	q := r.URL.Query()
	lat, err1 := strconv.ParseFloat(q.Get("lat"), 64)
	lng, err2 := strconv.ParseFloat(q.Get("lng"), 64)
	if err1 != nil || err2 != nil {
		badRequest(w, "lat and lng are required")
		return Point{}, false
	}
	if p := (Point{lat, lng}); p.Valid() {
		return p, true
	}
	writeErr(w, ErrBadLocation)
	return Point{}, false
}

func (s *Service) search(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	p, ok := place(w, r)
	if !ok {
		return
	}
	if len(q.Get("q")) > maxQueryLen {
		badRequest(w, fmt.Sprintf("q is longer than %d characters", maxQueryLen))
		return
	}
	e, err := s.P.EngineByName(q.Get("city"))
	if err != nil {
		writeErr(w, err)
		return
	}
	limit, _ := strconv.Atoi(q.Get("limit"))
	if limit <= 0 || limit > 50 {
		limit = 20
	}
	res, st := s.P.Cat.Search(e.City, p, q.Get("q"), s.clock.Now(), limit, e.ETA)
	if res == nil {
		res = []SearchResult{}
	}
	writeJSON(w, 200, map[string]any{"results": res, "stats": st, "degraded": s.Shed.Degraded()})
}

// MenuItemView is a menu item with availability (a snapshot: stale for up
// to the cache TTL, re-checked at order time).
type MenuItemView struct {
	MenuItem
	Available bool `json:"available"`
	Left      *int `json:"left,omitempty"`
}

func (s *Service) loadMenu(id string) ([]byte, error) {
	if s.cfg.MenuDelay > 0 {
		time.Sleep(s.cfg.MenuDelay)
	}
	e, err := s.P.EngineFor(id)
	if err != nil {
		return nil, err
	}
	r, err := s.P.Cat.Get(id)
	if err != nil {
		return nil, err
	}
	items := make([]MenuItemView, 0, len(r.Menu))
	for _, it := range r.Menu {
		v := MenuItemView{MenuItem: it, Available: true}
		if n, limited := e.Inv.Left(id, it.ID); limited {
			left := n
			v.Left, v.Available = &left, n > 0
		}
		items = append(items, v)
	}
	return json.Marshal(map[string]any{"restaurant_id": r.ID, "name": r.Name, "cuisines": r.Cuisines,
		"open": r.OpenAt(s.clock.Now()), "items": items})
}

func (s *Service) menu(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	body, out, err := s.P.Cache.GetOrLoad(r.Context(), id, s.clock.Now, func() ([]byte, error) { return s.loadMenu(id) })
	s.M.MenuCache.Inc(string(out))
	if err != nil {
		writeErr(w, err)
		return
	}
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("X-Cache", string(out))
	w.WriteHeader(200)
	_, _ = w.Write(body)
}

func (s *Service) cityOf(w http.ResponseWriter, id string) (*Engine, bool) {
	e, err := s.P.EngineFor(id)
	if err != nil {
		writeErr(w, err)
		return nil, false
	}
	return e, true
}

func (s *Service) quote(w http.ResponseWriter, r *http.Request) {
	var req PlaceRequest
	if err := decode(r, &req); err != nil || len(req.CustomerID) > maxIDLen {
		badRequest(w, "invalid JSON body")
		return
	}
	e, ok := s.cityOf(w, req.RestaurantID)
	if !ok {
		return
	}
	q, err := e.Quote(req)
	if err != nil {
		writeErr(w, err)
		return
	}
	writeJSON(w, 200, q)
}

func (s *Service) placeOrder(w http.ResponseWriter, r *http.Request) {
	key := r.Header.Get("Idempotency-Key")
	if key == "" || len(key) > maxIDLen {
		badRequest(w, fmt.Sprintf("an Idempotency-Key header of 1 to %d characters is required", maxIDLen))
		return
	}
	var req PlaceRequest
	if err := decode(r, &req); err != nil || req.CustomerID == "" || len(req.CustomerID) > maxIDLen {
		badRequest(w, "invalid JSON body (customer_id, restaurant_id, items, drop)")
		return
	}
	req.IdempotencyKey = key
	e, ok := s.cityOf(w, req.RestaurantID)
	if !ok {
		return
	}
	o, replay, err := e.PlaceOrder(req)
	if err != nil {
		writeErr(w, err)
		return
	}
	s.log.Info("order placed", "request_id", RequestID(r.Context()), "order_id", o.ID, "replay", replay)
	if replay {
		w.Header().Set("Idempotent-Replay", "true")
		writeJSON(w, 200, o)
		return
	}
	writeJSON(w, http.StatusCreated, o)
}

func (s *Service) getOrder(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	e, ok := s.cityOf(w, id)
	if !ok {
		return
	}
	o, err := e.Get(id)
	if err != nil {
		writeErr(w, err)
		return
	}
	writeJSON(w, 200, o)
}

func (s *Service) trackOrder(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	cust := r.Header.Get("X-Customer-Id")
	if cust == "" {
		cust = r.URL.Query().Get("customer_id")
	}
	if cust == "" {
		badRequest(w, "customer_id is required")
		return
	}
	e, ok := s.cityOf(w, id)
	if !ok {
		return
	}
	// The limit counts against the customer the order belongs to, not against
	// whatever name the caller sends: a new name for every poll would have a
	// new allowance each time.
	o, err := e.Get(id)
	if err == nil && o.CustomerID != cust {
		err = ErrWrongActor
	}
	if err != nil {
		writeErr(w, err)
		return
	}
	if ok, wait := s.track.Allow(e.Code + "|" + o.CustomerID); !ok {
		s.M.RateLimited.Inc("track")
		w.Header().Set("Retry-After", strconv.Itoa(int(wait.Seconds())+1))
		writeJSON(w, http.StatusTooManyRequests, map[string]any{"error": "polling too often", "code": "rate_limited",
			"retry_after_ms": wait.Milliseconds()})
		return
	}
	after, _ := strconv.Atoi(r.URL.Query().Get("after_version"))
	waitMs, _ := strconv.Atoi(r.URL.Query().Get("wait_ms"))
	if after > 0 && waitMs > 0 {
		ch, ver, err := e.Watch(id)
		if err != nil {
			writeErr(w, err)
			return
		}
		if ver <= after {
			s.waitForChange(r.Context(), ch, waitMs)
		}
	}
	v, err := e.Track(id)
	if err != nil {
		writeErr(w, err)
		return
	}
	poll := 5000
	if s.Shed.Degraded() {
		poll = 15000 // shedding: ask clients to poll less often
	}
	writeJSON(w, 200, map[string]any{"tracking": v, "poll_after_ms": poll})
}

// waitForChange parks a long-poll until its order changes, for at most waitMs
// or MaxLongPoll. A waiting request does no work, so it gives its slot under
// the concurrency limit back: otherwise a few hundred waiting customers would
// shut out menus and searches on an idle node. Waiting polls have their own
// limit; over it the poll is answered at once with the current state.
func (s *Service) waitForChange(ctx context.Context, ch <-chan struct{}, waitMs int) {
	defer s.waiting.Add(-1)
	if s.waiting.Add(1) > int64(s.cfg.MaxWaiting) {
		return
	}
	if sl, ok := ctx.Value(slotKey{}).(*slot); ok {
		sl.release()
	}
	t := time.NewTimer(min(time.Duration(min(waitMs, 1e6))*time.Millisecond, s.cfg.MaxLongPoll))
	defer t.Stop()
	select {
	case <-ch:
	case <-t.C:
	case <-s.stopping:
	case <-ctx.Done():
	}
}

func (s *Service) cancelOrder(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	var body struct {
		CustomerID string `json:"customer_id"`
	}
	if err := decode(r, &body); err != nil {
		badRequest(w, "invalid JSON body")
		return
	}
	e, ok := s.cityOf(w, id)
	if !ok {
		return
	}
	o, err := e.Cancel(body.CustomerID, id)
	if err != nil {
		writeErr(w, err)
		return
	}
	writeJSON(w, 200, o)
}

func (s *Service) tabletOrders(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	e, ok := s.cityOf(w, id)
	if !ok {
		return
	}
	list := e.PendingForRestaurant(id)
	if list == nil {
		list = []Order{}
	}
	writeJSON(w, 200, map[string]any{"orders": list})
}

func (s *Service) tabletAction(w http.ResponseWriter, r *http.Request) {
	rid, oid, action := r.PathValue("id"), r.PathValue("oid"), r.PathValue("action")
	var body struct {
		PrepMinutes float64 `json:"prep_minutes"`
		Reason      string  `json:"reason"`
	}
	if r.ContentLength != 0 {
		if err := decode(r, &body); err != nil {
			badRequest(w, "invalid JSON body")
			return
		}
	}
	e, ok := s.cityOf(w, rid)
	if !ok {
		return
	}
	var o Order
	var err error
	switch action {
	case "accept":
		o, err = e.Accept(rid, oid, body.PrepMinutes)
	case "reject":
		o, err = e.Reject(rid, oid, body.Reason)
	case "ready":
		o, err = e.MarkReady(rid, oid)
	default:
		writeErr(w, ErrNotFound)
		return
	}
	if err != nil {
		writeErr(w, err)
		return
	}
	writeJSON(w, 200, o)
}

func (s *Service) riderLocation(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	var body struct {
		Lat float64 `json:"lat"`
		Lng float64 `json:"lng"`
		Seq int64   `json:"seq"`
	}
	if err := decode(r, &body); err != nil {
		badRequest(w, "invalid JSON body (lat, lng, seq)")
		return
	}
	e, ok := s.cityOf(w, id)
	if !ok {
		return
	}
	at := Point{body.Lat, body.Lng}
	accepted, err := e.Location(id, at, body.Seq)
	if err != nil {
		writeErr(w, err)
		return
	}
	writeJSON(w, 200, map[string]any{"accepted": accepted, "cell": Cell(at)})
}

func (s *Service) riderAssignments(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	e, ok := s.cityOf(w, id)
	if !ok {
		return
	}
	list, err := e.Assignments(id)
	if err != nil {
		writeErr(w, err)
		return
	}
	writeJSON(w, 200, map[string]any{"tasks": list})
}

func (s *Service) riderAction(w http.ResponseWriter, r *http.Request) {
	rid, oid, action := r.PathValue("id"), r.PathValue("oid"), r.PathValue("action")
	e, ok := s.cityOf(w, rid)
	if !ok {
		return
	}
	var o Order
	var err error
	switch action {
	case "pickup":
		o, err = e.Pickup(rid, oid)
	case "deliver":
		o, err = e.Deliver(rid, oid)
	default:
		writeErr(w, ErrNotFound)
		return
	}
	if err != nil {
		writeErr(w, err)
		return
	}
	writeJSON(w, 200, o)
}

func (s *Service) recommendations(w http.ResponseWriter, r *http.Request) {
	p, ok := place(w, r)
	if !ok {
		return
	}
	e, err := s.P.EngineByName(r.URL.Query().Get("city"))
	if err != nil {
		writeErr(w, err)
		return
	}
	res, _ := s.P.Cat.Search(e.City, p, "", s.clock.Now(), 5, e.ETA)
	if res == nil {
		res = []SearchResult{}
	}
	writeJSON(w, 200, map[string]any{"recommended": res})
}
