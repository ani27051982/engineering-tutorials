//go:build integration

// Package integration runs the food-delivery API over real localhost HTTP
// (port 0) on a virtual clock: one order through every service, duplicate
// POSTs, long-polling, tracking rate limits, priority shedding, error
// codes, JSON logs with request ids and /metrics. Nothing here asserts on
// wall-clock speed. Run with
//
//	go test -tags integration ./tests/integration/
//
// Author: Animesh Kumar Dubey
package integration

import (
	"bytes"
	"encoding/json"
	"fmt"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	fd "tutorials/system-design/full-systems/food-delivery"
	"tutorials/system-design/full-systems/food-delivery/internal/sim"
)

type syncBuffer struct {
	mu sync.Mutex
	b  bytes.Buffer
}

func (s *syncBuffer) Write(p []byte) (int, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.b.Write(p)
}

func (s *syncBuffer) String() string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.b.String()
}

type env struct {
	svc   *fd.Service
	p     *fd.Platform
	url   string
	clock *fd.ManualClock
	logs  *syncBuffer
}

func start(t *testing.T, cfg fd.ServiceConfig) *env {
	t.Helper()
	e := &env{clock: fd.NewManualClock(fd.Epoch), logs: &syncBuffer{}}
	log := slog.New(slog.NewJSONHandler(e.logs, nil))
	e.p = fd.NewPlatform(fd.PlatformConfig{Engine: fd.DefaultEngineConfig(), Cache: fd.DefaultCacheConfig(), Clock: e.clock,
		Metrics: fd.NewMetrics(), Logger: log})
	for _, c := range fd.DefaultCities() {
		c.Restaurants, c.Riders = 30, 20
		e.p.LaunchCity(c)
	}
	cfg.Platform, cfg.Clock, cfg.Logger = e.p, e.clock, log
	e.svc = fd.NewService(cfg)
	srv := httptest.NewServer(e.svc.Handler()) // 127.0.0.1:0
	t.Cleanup(srv.Close)
	e.url = srv.URL
	return e
}

type reply struct {
	status int
	header http.Header
	body   map[string]any
	raw    string
}

func (e *env) do(t *testing.T, method, path string, body any, headers ...string) reply {
	t.Helper()
	var rd *bytes.Reader
	switch b := body.(type) {
	case nil:
		rd = bytes.NewReader(nil)
	case string:
		rd = bytes.NewReader([]byte(b))
	default:
		data, _ := json.Marshal(b)
		rd = bytes.NewReader(data)
	}
	req, _ := http.NewRequest(method, e.url+path, rd)
	for i := 0; i+1 < len(headers); i += 2 {
		req.Header.Set(headers[i], headers[i+1])
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	var buf bytes.Buffer
	_, _ = buf.ReadFrom(resp.Body)
	r := reply{status: resp.StatusCode, header: resp.Header, raw: buf.String()}
	_ = json.Unmarshal(buf.Bytes(), &r.body)
	return r
}

func (e *env) tick(d time.Duration) {
	for t := time.Duration(0); t < d; t += 10 * time.Second {
		e.clock.Advance(10 * time.Second)
		e.p.Tick()
	}
}

func openRestaurant(t *testing.T, e *env, code string) fd.Restaurant {
	t.Helper()
	for _, r := range e.p.SortedRestaurants(code) {
		if r.OpenAt(e.clock.Now()) && r.Menu[len(r.Menu)-1].Stock > 0 {
			return r
		}
	}
	t.Fatal("no open restaurant with a limited dish")
	return fd.Restaurant{}
}

func TestOneOrderThroughEveryService(t *testing.T) {
	e := start(t, fd.ServiceConfig{})
	r := openRestaurant(t, e, "blr")
	home := fd.Offset(r.Loc, 1.2, 0.5)

	s := e.do(t, "GET", fmt.Sprintf("/v1/restaurants/search?city=bengaluru&lat=%f&lng=%f", home.Lat, home.Lng), nil)
	if s.status != 200 || !strings.Contains(s.raw, r.ID) {
		t.Fatalf("search: %d %s", s.status, s.raw)
	}
	m1 := e.do(t, "GET", "/v1/restaurants/"+r.ID+"/menu", nil)
	m2 := e.do(t, "GET", "/v1/restaurants/"+r.ID+"/menu", nil)
	if m1.header.Get("X-Cache") != "miss" || m2.header.Get("X-Cache") != "hit" || m1.raw != m2.raw {
		t.Fatalf("menu cache: %q then %q", m1.header.Get("X-Cache"), m2.header.Get("X-Cache"))
	}
	cart := map[string]any{"customer_id": "cust-1", "restaurant_id": r.ID, "drop": home,
		"items": []fd.Line{{ItemID: r.Menu[0].ID, Qty: 2}}}
	q := e.do(t, "POST", "/v1/quote", cart)
	if q.status != 200 || q.body["total_paise"].(float64) <= 0 {
		t.Fatalf("quote %d %s", q.status, q.raw)
	}
	if n := e.do(t, "POST", "/v1/orders", cart); n.status != 400 {
		t.Fatal("an order needs an Idempotency-Key")
	}
	o := e.do(t, "POST", "/v1/orders", cart, "Idempotency-Key", "k-1", "X-Request-Id", "my-req-1")
	if o.status != 201 || o.header.Get("X-Request-Id") != "my-req-1" {
		t.Fatalf("place: %d %s", o.status, o.raw)
	}
	id := o.body["id"].(string)
	again := e.do(t, "POST", "/v1/orders", cart, "Idempotency-Key", "k-1")
	if again.status != 200 || again.header.Get("Idempotent-Replay") != "true" || again.body["id"] != id {
		t.Fatal("a duplicate POST returns the first order")
	}
	if o.body["quote"].(map[string]any)["total_paise"] != q.body["total_paise"] {
		t.Fatal("the order is charged what was quoted")
	}

	e.tick(10 * time.Second)
	tab := e.do(t, "GET", "/v1/restaurants/"+r.ID+"/orders", nil)
	if !strings.Contains(tab.raw, id) {
		t.Fatal("the paid order shows on the tablet")
	}
	if a := e.do(t, "POST", "/v1/restaurants/"+r.ID+"/orders/"+id+"/accept", map[string]any{"prep_minutes": 10}); a.status != 200 || a.body["state"] != "preparing" {
		t.Fatalf("accept %d %s", a.status, a.raw)
	}
	// every rider pings; the nearest free one gets the order before it is ready
	rider := ""
	seq := 1
	for i := 0; i < 120 && rider == ""; i++ {
		for d := 1; d <= 20; d++ {
			rid := fmt.Sprintf("blr-d%04d", d)
			e.do(t, "POST", "/v1/riders/"+rid+"/location", map[string]any{"lat": r.Loc.Lat + float64(d)*0.003, "lng": r.Loc.Lng, "seq": seq})
		}
		seq++
		e.tick(10 * time.Second)
		g := e.do(t, "GET", "/v1/orders/"+id, nil)
		if v, ok := g.body["rider_id"].(string); ok {
			rider = v
		}
	}
	if rider == "" {
		t.Fatal("no rider assigned")
	}
	if w := e.do(t, "POST", "/v1/riders/blr-d0099/orders/"+id+"/pickup", nil); w.status != 404 && w.status != 403 {
		t.Fatalf("someone else's order: %d", w.status)
	}
	tasks := e.do(t, "GET", "/v1/riders/"+rider+"/assignments", nil)
	if !strings.Contains(tasks.raw, id) {
		t.Fatal("the rider sees the task")
	}
	e.do(t, "POST", "/v1/restaurants/"+r.ID+"/orders/"+id+"/ready", nil)
	if p := e.do(t, "POST", "/v1/riders/"+rider+"/orders/"+id+"/pickup", nil); p.status != 200 {
		t.Fatalf("pickup %d %s", p.status, p.raw)
	}
	d := e.do(t, "POST", "/v1/riders/"+rider+"/orders/"+id+"/deliver", nil)
	if d.status != 200 || d.body["state"] != "delivered" {
		t.Fatalf("deliver %d %s", d.status, d.raw)
	}

	met := e.do(t, "GET", "/metrics", nil).raw
	for _, want := range []string{
		`orders_placed_total{city="blr"} 1`,
		`orders_finished_total{state="delivered"} 1`,
		`payment_calls_total{op="charge",outcome="captured"} 1`,
		`http_requests_total{route="place_order",code="201"} 1`,
		`http_requests_total{route="place_order",code="200"} 1`,
		`http_request_duration_seconds_count{route="search"} 1`,
		"assignment_latency_seconds_count 1",
		"eta_abs_error_seconds_count 1",
		"orders_per_minute",
		"rider_utilisation",
	} {
		if !strings.Contains(met, want) {
			t.Errorf("/metrics lacks %q", want)
		}
	}
	// one JSON log line per request, each with its request id
	lines := strings.Split(strings.TrimSpace(e.logs.String()), "\n")
	requests := 0
	for _, l := range lines {
		var entry map[string]any
		if err := json.Unmarshal([]byte(l), &entry); err != nil {
			t.Fatalf("log line is not JSON: %s", l)
		}
		if entry["msg"] == "request" {
			requests++
			if s, _ := entry["request_id"].(string); s == "" {
				t.Fatalf("no request id: %s", l)
			}
		}
	}
	if !strings.Contains(e.logs.String(), `"request_id":"my-req-1"`) || requests < 20 {
		t.Fatalf("request logs: %d", requests)
	}
}

func TestLongPollWakesOnChange(t *testing.T) {
	e := start(t, fd.ServiceConfig{})
	r := openRestaurant(t, e, "bom")
	o := e.do(t, "POST", "/v1/orders", map[string]any{"customer_id": "c", "restaurant_id": r.ID, "drop": fd.Offset(r.Loc, 1, 0),
		"items": []fd.Line{{ItemID: r.Menu[0].ID, Qty: 1}}}, "Idempotency-Key", "k")
	id := o.body["id"].(string)
	done := make(chan reply, 1)
	go func() {
		done <- e.do(t, "GET", "/v1/orders/"+id+"/track?after_version=1&wait_ms=20000&customer_id=c", nil)
	}()
	e.tick(10 * time.Second) // payment captured: version 2
	got := <-done
	tr := got.body["tracking"].(map[string]any)
	if got.status != 200 || tr["version"].(float64) < 2 || got.body["poll_after_ms"].(float64) != 5000 {
		t.Fatalf("%d %s", got.status, got.raw)
	}
}

func TestTrackingIsRateLimitedPerCustomer(t *testing.T) {
	e := start(t, fd.ServiceConfig{})
	r := openRestaurant(t, e, "del")
	o := e.do(t, "POST", "/v1/orders", map[string]any{"customer_id": "c", "restaurant_id": r.ID, "drop": fd.Offset(r.Loc, 1, 0),
		"items": []fd.Line{{ItemID: r.Menu[0].ID, Qty: 1}}}, "Idempotency-Key", "k")
	id := o.body["id"].(string)
	for i := 0; i < 5; i++ {
		if g := e.do(t, "GET", "/v1/orders/"+id+"/track", nil, "X-Customer-Id", "c"); g.status != 200 {
			t.Fatalf("poll %d: %d", i+1, g.status)
		}
	}
	g := e.do(t, "GET", "/v1/orders/"+id+"/track", nil, "X-Customer-Id", "c")
	if g.status != 429 || g.body["code"] != "rate_limited" || g.header.Get("Retry-After") == "" {
		t.Fatalf("6th poll: %d %s", g.status, g.raw)
	}
	if other := e.do(t, "GET", "/v1/orders/"+id+"/track", nil, "X-Customer-Id", "someone-else"); other.status != 200 {
		t.Fatal("limits are per customer")
	}
	e.clock.Advance(time.Second)
	if g := e.do(t, "GET", "/v1/orders/"+id+"/track", nil, "X-Customer-Id", "c"); g.status != 200 {
		t.Fatal("one token per second refills")
	}
	if !strings.Contains(e.do(t, "GET", "/metrics", nil).raw, `requests_rate_limited_total{route="track"} 1`) {
		t.Fatal("counted")
	}
}

func TestOptionalWorkIsShedBeforeOrders(t *testing.T) {
	e := start(t, fd.ServiceConfig{ShedLimit: 2, MenuDelay: 300 * time.Millisecond})
	r := openRestaurant(t, e, "blr")
	done := make(chan reply, 1)
	go func() { done <- e.do(t, "GET", "/v1/restaurants/"+r.ID+"/menu", nil) }() // a slow cold menu load holds one slot
	for e.svc.Shed.InFlight() == 0 {
		time.Sleep(time.Millisecond)
	}
	rec := e.do(t, "GET", fmt.Sprintf("/v1/recommendations?city=bengaluru&lat=%f&lng=%f", r.Loc.Lat, r.Loc.Lng), nil)
	if rec.status != 503 || rec.header.Get("X-Shed-Reason") != "optional" || rec.header.Get("Retry-After") == "" {
		t.Fatalf("recommendations: %d %v", rec.status, rec.header)
	}
	o := e.do(t, "POST", "/v1/orders", map[string]any{"customer_id": "c", "restaurant_id": r.ID, "drop": fd.Offset(r.Loc, 1, 0),
		"items": []fd.Line{{ItemID: r.Menu[0].ID, Qty: 1}}}, "Idempotency-Key", "k")
	if o.status != 201 {
		t.Fatalf("an order is critical and still admitted: %d %s", o.status, o.raw)
	}
	if m := <-done; m.status != 200 {
		t.Fatal("the menu load finishes")
	}
	met := e.do(t, "GET", "/metrics", nil).raw
	if !strings.Contains(met, `requests_shed_total{class="optional"} 1`) {
		t.Fatal("shed counted")
	}
	// while degraded, tracking asks clients to poll less often
	id := o.body["id"].(string)
	tr := e.do(t, "GET", "/v1/orders/"+id+"/track?customer_id=c", nil)
	if tr.body["poll_after_ms"].(float64) != 15000 {
		t.Fatalf("degraded poll interval: %s", tr.raw)
	}
}

func TestErrorCodes(t *testing.T) {
	e := start(t, fd.ServiceConfig{})
	r := openRestaurant(t, e, "blr")
	limited := r.Menu[len(r.Menu)-1]
	place := func(key string, body map[string]any) reply {
		return e.do(t, "POST", "/v1/orders", body, "Idempotency-Key", key)
	}
	base := func() map[string]any {
		return map[string]any{"customer_id": "c", "restaurant_id": r.ID, "drop": fd.Offset(r.Loc, 1, 0), "items": []fd.Line{{ItemID: r.Menu[0].ID, Qty: 1}}}
	}
	cases := []struct {
		name   string
		got    reply
		status int
		code   string
	}{
		{"unknown restaurant", e.do(t, "GET", "/v1/restaurants/blr-r9999/menu", nil), 404, "not_found"},
		{"unknown city", e.do(t, "GET", "/v1/restaurants/search?city=atlantis&lat=1&lng=1", nil), 404, "not_found"},
		{"missing lat", e.do(t, "GET", "/v1/restaurants/search?city=mumbai", nil), 400, "bad_request"},
		{"bad JSON", e.do(t, "POST", "/v1/quote", "{"), 400, "bad_request"},
		{"unknown field", e.do(t, "POST", "/v1/quote", `{"customer_id":"c","tip":5}`), 400, "bad_request"},
		{"not serviceable", place("k1", func() map[string]any { b := base(); b["drop"] = fd.Offset(r.Loc, 30, 0); return b }()), 422, "not_serviceable"},
		{"unknown coupon", place("k2", func() map[string]any { b := base(); b["coupon"] = "FREEFOOD"; return b }()), 422, "coupon_invalid"},
		{"too many of one item", place("k3", func() map[string]any {
			b := base()
			b["items"] = []fd.Line{{ItemID: r.Menu[0].ID, Qty: 21}}
			return b
		}()), 422, "invalid_cart"},
		{"sold out", place("k5", func() map[string]any {
			b := base()
			b["items"] = []fd.Line{{ItemID: limited.ID, Qty: 20}, {ItemID: limited.ID, Qty: 6}}
			return b
		}()), 409, "sold_out"},
	}
	for _, c := range cases {
		if c.got.status != c.status || c.got.body["code"] != c.code {
			t.Errorf("%s: %d %s, want %d %s", c.name, c.got.status, c.got.raw, c.status, c.code)
		}
	}
	o := place("k4", base())
	id := o.body["id"].(string)
	if a := e.do(t, "POST", "/v1/restaurants/"+r.ID+"/orders/"+id+"/accept", nil); a.status != 409 || a.body["code"] != "payment_pending" {
		t.Errorf("accept before payment: %d %s", a.status, a.raw)
	}
	if c := e.do(t, "POST", "/v1/orders/"+id+"/cancel", map[string]any{"customer_id": "intruder"}); c.status != 403 {
		t.Errorf("cancel by someone else: %d", c.status)
	}
	e.p.SetRegion("south", false)
	if d := e.do(t, "GET", "/v1/orders/"+id, nil); d.status != 503 || d.body["code"] != "region_unavailable" {
		t.Errorf("region down: %d %s", d.status, d.raw)
	}
	e.p.Failover("south")
	if d := e.do(t, "GET", "/v1/orders/"+id, nil); d.status != 200 {
		t.Errorf("after failover: %d", d.status)
	}
}

// The real-HTTP load test, small: every order ends terminal, nobody is
// charged twice, money balances, coupons and portions add up, and the
// client's counts equal /metrics.
func TestSmallRealHTTPRunAddsUp(t *testing.T) {
	res, err := sim.RunHTTP(8, 300)
	if err != nil {
		t.Fatal(err)
	}
	if err := res.Check(); err != nil {
		t.Fatal(err)
	}
	if res.Final["delivered"] == 0 || res.RateLimited == 0 || res.Replays == 0 {
		t.Fatalf("the run exercised too little: %+v", res.Final)
	}
}
