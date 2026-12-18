// The HTTP API of the platform: customer app (search, menu, quote, order,
// tracking, cancel), restaurant tablet, rider app, health and metrics.
// Every request gets a request id (X-Request-Id, generated if absent), a
// priority class for load shedding, a latency observation per route and one
// JSON log line.
//
// Author: Animesh Kumar Dubey

package delivery

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"strconv"
	"sync/atomic"
	"time"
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
	s := &Service{P: p, M: p.Metrics, Shed: NewShedder(cfg.ShedLimit, !cfg.NoShedding, clock),
		track: NewTokenBucket(cfg.TrackRate, cfg.TrackBurst, clock), log: cfg.Logger, clock: clock, cfg: cfg}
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
	r.NewGaugeFunc("http_in_flight", "Requests being served by this node.", nil, func() map[string]float64 {
		return map[string]float64{"": float64(s.Shed.InFlight())}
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

type ctxKey struct{}

// RequestID returns the request id of a request context.
func RequestID(ctx context.Context) string {
	v, _ := ctx.Value(ctxKey{}).(string)
	return v
}

type recorder struct {
	http.ResponseWriter
	code int
}

func (r *recorder) WriteHeader(c int) {
	r.code = c
	r.ResponseWriter.WriteHeader(c)
}

// Handler returns the HTTP routes.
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
	return mux
}

func (s *Service) wrap(route string, class Class, f http.HandlerFunc) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		start := time.Now()
		id := r.Header.Get("X-Request-Id")
		if id == "" {
			id = fmt.Sprintf("req-%07d", s.reqSeq.Add(1))
		}
		w.Header().Set("X-Request-Id", id)
		rec := &recorder{ResponseWriter: w, code: 200}
		if class != "" {
			if !s.Shed.Admit(class) {
				s.M.Shed.Inc(string(class))
				rec.Header().Set("X-Shed-Reason", string(class))
				rec.Header().Set("Retry-After", "2")
				writeJSON(rec, http.StatusServiceUnavailable, map[string]string{"error": "overloaded, try again", "code": "shed"})
				s.finish(rec, r, route, id, start)
				return
			}
			defer s.Shed.Done()
		}
		f(rec, r.WithContext(context.WithValue(r.Context(), ctxKey{}, id)))
		s.finish(rec, r, route, id, start)
	})
}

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
	dec := json.NewDecoder(io.LimitReader(r.Body, 1<<16))
	dec.DisallowUnknownFields()
	return dec.Decode(v)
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

func floatParam(r *http.Request, name string) (float64, bool) {
	v, err := strconv.ParseFloat(r.URL.Query().Get(name), 64)
	return v, err == nil
}

func (s *Service) search(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	lat, ok1 := floatParam(r, "lat")
	lng, ok2 := floatParam(r, "lng")
	if !ok1 || !ok2 {
		badRequest(w, "lat and lng are required")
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
	res, st := s.P.Cat.Search(e.City, Point{lat, lng}, q.Get("q"), s.clock.Now(), limit, e.ETA)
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
	if err := decode(r, &req); err != nil {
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
	if key == "" {
		badRequest(w, "Idempotency-Key header is required")
		return
	}
	var req PlaceRequest
	if err := decode(r, &req); err != nil || req.CustomerID == "" {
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
	if ok, wait := s.track.Allow("track|" + cust); !ok {
		s.M.RateLimited.Inc("track")
		w.Header().Set("Retry-After", strconv.Itoa(int(wait.Seconds())+1))
		writeJSON(w, http.StatusTooManyRequests, map[string]any{"error": "polling too often", "code": "rate_limited",
			"retry_after_ms": wait.Milliseconds()})
		return
	}
	e, ok := s.cityOf(w, id)
	if !ok {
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
			d := min(time.Duration(waitMs)*time.Millisecond, s.cfg.MaxLongPoll)
			t := time.NewTimer(d)
			select {
			case <-ch:
			case <-t.C:
			case <-r.Context().Done():
			}
			t.Stop()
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
	accepted, err := e.Location(id, Point{body.Lat, body.Lng}, body.Seq)
	if err != nil {
		writeErr(w, err)
		return
	}
	writeJSON(w, 200, map[string]any{"accepted": accepted, "cell": Cell(Point{body.Lat, body.Lng})})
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
	lat, ok1 := floatParam(r, "lat")
	lng, ok2 := floatParam(r, "lng")
	if !ok1 || !ok2 {
		badRequest(w, "lat and lng are required")
		return
	}
	e, err := s.P.EngineByName(r.URL.Query().Get("city"))
	if err != nil {
		writeErr(w, err)
		return
	}
	res, _ := s.P.Cat.Search(e.City, Point{lat, lng}, "", s.clock.Now(), 5, e.ETA)
	if res == nil {
		res = []SearchResult{}
	}
	writeJSON(w, 200, map[string]any{"recommended": res})
}
