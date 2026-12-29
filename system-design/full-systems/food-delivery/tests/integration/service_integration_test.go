//go:build integration

// Package integration runs the food-delivery API over real localhost HTTP
// (port 0) on a virtual clock: one order through every service, duplicate
// POSTs, long-polling, tracking rate limits, priority shedding, slow and
// oversized requests, error codes, JSON logs with request ids and /metrics. Nothing here asserts on
// wall-clock speed. Run with
//
//	go test -tags integration ./tests/integration/
//
// Author: Animesh Kumar Dubey
package integration

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"log/slog"
	"net"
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
	if other := e.do(t, "GET", "/v1/orders/"+id+"/track", nil, "X-Customer-Id", "someone-else"); other.status != 403 || other.body["code"] != "wrong_actor" {
		t.Fatal("another name gives no new allowance: the order is not theirs")
	}
	if none := e.do(t, "GET", "/v1/orders/"+id+"/track", nil); none.status != 400 {
		t.Fatal("a poll says which customer it is for")
	}
	o2 := e.do(t, "POST", "/v1/orders", map[string]any{"customer_id": "d", "restaurant_id": r.ID, "drop": fd.Offset(r.Loc, 1, 0),
		"items": []fd.Line{{ItemID: r.Menu[0].ID, Qty: 1}}}, "Idempotency-Key", "k")
	if g := e.do(t, "GET", "/v1/orders/"+o2.body["id"].(string)+"/track", nil, "X-Customer-Id", "d"); g.status != 200 {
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
		{"latitude 91", e.do(t, "GET", "/v1/restaurants/search?city=blr&lat=91&lng=0", nil), 400, "bad_request"},
		{"latitude NaN", e.do(t, "GET", "/v1/recommendations?city=blr&lat=NaN&lng=0", nil), 400, "bad_request"},
		{"very long query", e.do(t, "GET", "/v1/restaurants/search?city=blr&lat=12.9&lng=77.6&q="+strings.Repeat("a+", 200), nil), 400, "bad_request"},
		{"rider off the map", e.do(t, "POST", "/v1/riders/blr-d0001/location", `{"lat":999,"lng":0,"seq":9}`), 400, "bad_request"},
		{"two JSON values", e.do(t, "POST", "/v1/quote", `{"customer_id":"c"} {"customer_id":"d"}`), 400, "bad_request"},
		{"body over 64 KB", e.do(t, "POST", "/v1/quote", `{"customer_id":"`+strings.Repeat("c", 70000)+`"}`), 413, "body_too_large"},
		{"very long key", place(strings.Repeat("k", 129), base()), 400, "bad_request"},
		{"unknown path", e.do(t, "GET", "/v1/nothing", nil), 404, "not_found"},
		{"wrong method", e.do(t, "DELETE", "/v1/orders", nil), 405, "method_not_allowed"},
		{"price went up", place("k6", func() map[string]any { b := base(); b["expected_total_paise"] = 1; return b }()), 409, "price_changed"},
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
	expect := func(name string, got reply, status int, code string) {
		t.Helper()
		if got.status != status || got.body["code"] != code {
			t.Errorf("%s: %d %s, want %d %s", name, got.status, got.raw, status, code)
		}
	}
	other := base()
	other["items"] = []fd.Line{{ItemID: r.Menu[1].ID, Qty: 3}}
	expect("same key, other cart", place("k4", other), 422, "idempotency_key_reused")

	// coupons: one with a single use, one that is once per customer
	eng, _ := e.p.Engine("blr")
	eng.Coupons.Add(fd.Coupon{Code: "ONE", PercentOff: 50, MaxDiscount: 1000, TotalLimit: 1})
	eng.Coupons.Add(fd.Coupon{Code: "MINE", PercentOff: 50, MaxDiscount: 1000, TotalLimit: 9, PerCustomer: 1})
	with := func(coupon string) map[string]any { b := base(); b["coupon"] = coupon; return b }
	for _, c := range []string{"ONE", "MINE"} {
		if g := place("first-"+c, with(c)); g.status != 201 {
			t.Fatalf("first use of %s: %d %s", c, g.status, g.raw)
		}
	}
	expect("coupon used up", place("k7", with("ONE")), 409, "coupon_exhausted")
	expect("coupon used by this customer", place("k8", with("MINE")), 409, "coupon_already_used")
	// a quote reports what the order would refuse, and still gives a price
	for _, c := range []string{"ONE", "MINE", "FREEFOOD"} {
		q := e.do(t, "POST", "/v1/quote", with(c))
		if msg, _ := q.body["coupon_error"].(string); q.status != 200 || msg == "" || q.body["discount_paise"].(float64) != 0 {
			t.Errorf("quote with %s: %d %s", c, q.status, q.raw)
		}
	}

	e.tick(10 * time.Second) // paid
	e.clock.Advance(3*time.Minute + time.Second)
	expect("accept after the window", e.do(t, "POST", "/v1/restaurants/"+r.ID+"/orders/"+id+"/accept", nil), 409, "accept_timed_out")
	expect("ready on a cancelled order", e.do(t, "POST", "/v1/restaurants/"+r.ID+"/orders/"+id+"/ready", nil), 409, "invalid_state")
	e.p.SetRegion("south", false)
	if d := e.do(t, "GET", "/v1/orders/"+id, nil); d.status != 503 || d.body["code"] != "region_unavailable" {
		t.Errorf("region down: %d %s", d.status, d.raw)
	}
	e.p.Failover("south")
	if d := e.do(t, "GET", "/v1/orders/"+id, nil); d.status != 200 {
		t.Errorf("after failover: %d", d.status)
	}
	e.clock.Set(fd.Epoch.Add(10 * time.Hour)) // 05:00
	expect("closed", place("k9", base()), 422, "closed")
}

// newOrder places one order of customer cust and returns its id.
func (e *env) newOrder(t *testing.T, r fd.Restaurant, cust string) string {
	t.Helper()
	o := e.do(t, "POST", "/v1/orders", map[string]any{"customer_id": cust, "restaurant_id": r.ID, "drop": fd.Offset(r.Loc, 1, 0),
		"items": []fd.Line{{ItemID: r.Menu[0].ID, Qty: 1}}}, "Idempotency-Key", "k")
	if o.status != 201 {
		t.Fatalf("place: %d %s", o.status, o.raw)
	}
	return o.body["id"].(string)
}

// Customers who wait in a long-poll do no work on the node, so they must not
// use up its slots. (With the slot kept, 9 waiting customers shut out every
// menu read on this node of 10 slots.)
func TestWaitingLongPollsLeaveRoomForMenus(t *testing.T) {
	e := start(t, fd.ServiceConfig{ShedLimit: 10, TrackBurst: 100, TrackRate: 1, MaxWaiting: 12})
	r := openRestaurant(t, e, "blr")
	id := e.newOrder(t, r, "c")
	done := make(chan reply, 12)
	deadline := time.Now().Add(20 * time.Second)
	for i := 1; i <= 12; i++ { // one after another: a poll holds a slot until it starts to wait
		go func() {
			done <- e.do(t, "GET", "/v1/orders/"+id+"/track?after_version=1&wait_ms=25000&customer_id=c", nil)
		}()
		for !strings.Contains(e.do(t, "GET", "/metrics", nil).raw, fmt.Sprintf("\nlong_polls_waiting %d\n", i)) {
			if time.Now().After(deadline) {
				t.Fatalf("poll %d never waited", i)
			}
			time.Sleep(time.Millisecond)
		}
	}
	for i := 0; i < 5; i++ {
		if m := e.do(t, "GET", "/v1/restaurants/"+r.ID+"/menu", nil); m.status != 200 {
			t.Fatalf("a menu read next to waiting customers: %d %s", m.status, m.raw)
		}
	}
	// the limit of 12 is reached: the next poll is answered at once
	if g := e.do(t, "GET", "/v1/orders/"+id+"/track?after_version=1&wait_ms=25000&customer_id=c", nil); g.status != 200 || g.body["tracking"].(map[string]any)["version"].(float64) != 1 {
		t.Fatalf("over the limit: %d %s", g.status, g.raw)
	}
	e.tick(10 * time.Second) // payment captured: everybody wakes
	for i := 0; i < 12; i++ {
		if g := <-done; g.status != 200 || g.body["tracking"].(map[string]any)["version"].(float64) < 2 {
			t.Fatalf("woken poll: %d %s", g.status, g.raw)
		}
	}
	if n := e.svc.Shed.InFlight(); n != 0 {
		t.Fatalf("%d slots in use after all requests ended", n)
	}
}

// Clients that never finish their body must not use up the slots either.
func TestUnfinishedBodiesDoNotBlockOrders(t *testing.T) {
	e := start(t, fd.ServiceConfig{ShedLimit: 4})
	r := openRestaurant(t, e, "blr")
	for i := 0; i < 20; i++ {
		c, err := net.Dial("tcp", strings.TrimPrefix(e.url, "http://"))
		if err != nil {
			t.Fatal(err)
		}
		defer c.Close()
		fmt.Fprint(c, "POST /v1/orders HTTP/1.1\r\nHost: x\r\nIdempotency-Key: k\r\nContent-Length: 100\r\n\r\n{")
	}
	for i := 0; i < 50; i++ {
		e.newOrder(t, r, fmt.Sprint("c", i))
	}
}

// Shutdown answers waiting long-polls instead of cutting them off.
func TestShutdownAnswersWaitingLongPolls(t *testing.T) {
	e := start(t, fd.ServiceConfig{})
	r := openRestaurant(t, e, "blr")
	id := e.newOrder(t, r, "c")
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	srv := e.svc.HTTPServer()
	go func() { _ = srv.Serve(ln) }()
	type answer struct {
		status int
		err    error
	}
	done := make(chan answer, 1)
	go func() {
		resp, err := http.Get("http://" + ln.Addr().String() + "/v1/orders/" + id + "/track?after_version=1&wait_ms=25000&customer_id=c")
		if err != nil {
			done <- answer{err: err}
			return
		}
		defer resp.Body.Close()
		_, err = io.Copy(io.Discard, resp.Body)
		done <- answer{resp.StatusCode, err}
	}()
	deadline := time.Now().Add(20 * time.Second)
	for !strings.Contains(e.do(t, "GET", "/metrics", nil).raw, "\nlong_polls_waiting 1\n") {
		if time.Now().After(deadline) {
			t.Fatal("the poll never waited")
		}
		time.Sleep(time.Millisecond)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	if err := srv.Shutdown(ctx); err != nil {
		t.Fatalf("shutdown: %v", err)
	}
	if a := <-done; a.err != nil || a.status != 200 {
		t.Fatalf("the waiting poll got %d %v", a.status, a.err)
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
