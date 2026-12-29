// The real-HTTP half of make load-test: the whole platform behind its HTTP
// API on a random loopback port, driven by concurrent clients playing
// customers, restaurant tablets and riders through every phase of an order,
// on a virtual clock that the driver advances between phases (so payment
// retries, acceptance timeouts and dispatch windows happen in seconds).
//
// It prints requests per second and per-API latency (machine dependent) and
// checks only correctness: every response has an expected status, no order
// is left in a non-terminal state, nobody is charged twice, money captured
// minus refunded equals the delivered orders, no coupon is used beyond its
// limit, no limited item is oversold, duplicate POSTs return the first
// order, and the client's counts equal the server's metrics.
//
// Author: Animesh Kumar Dubey

package sim

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"sort"
	"strings"
	"sync"
	"time"

	fd "tutorials/system-design/full-systems/food-delivery"
)

// HTTPResult is what the real run measured.
type HTTPResult struct {
	Clients, Orders int
	Requests        int
	Elapsed         time.Duration
	RPS             float64
	ByStatus        map[int]int
	Unexpected      []string
	Latency         map[string][]float64 // route -> ms
	Created         int
	Replays         int
	GaveUp          map[string]int // checkouts that ended without an order, by last error code
	ReplayMismatch  int
	SoldOutRetries  int
	CouponRetries   int
	RateLimited     int
	Rounds          int
	Final           map[string]int // terminal state -> orders
	NonTerminal     int
	DoubleCharged   int
	MoneyBalanced   bool
	Captured        fd.Money
	Refunded        fd.Money
	CouponUsed      map[string]int
	CouponDelivered map[string]int
	CouponLimit     int
	Oversold        int
	MetricPlaced    float64
	MetricRequests  float64
}

type client struct {
	base string
	hc   *http.Client
	mu   sync.Mutex
	res  *HTTPResult
}

func (c *client) do(route, method, path string, body any, hdr map[string]string, want ...int) (int, []byte) {
	var rd io.Reader
	if body != nil {
		b, _ := json.Marshal(body)
		rd = bytes.NewReader(b)
	}
	req, _ := http.NewRequest(method, c.base+path, rd)
	for k, v := range hdr {
		req.Header.Set(k, v)
	}
	t0 := time.Now()
	resp, err := c.hc.Do(req)
	ms := float64(time.Since(t0).Microseconds()) / 1000
	c.mu.Lock()
	defer c.mu.Unlock()
	c.res.Requests++
	if err != nil {
		c.res.Unexpected = append(c.res.Unexpected, fmt.Sprintf("%s %s: %v", method, path, err))
		return 0, nil
	}
	defer resp.Body.Close()
	data, _ := io.ReadAll(resp.Body)
	c.res.ByStatus[resp.StatusCode]++
	c.res.Latency[route] = append(c.res.Latency[route], ms)
	ok := false
	for _, w := range want {
		ok = ok || w == resp.StatusCode
	}
	if !ok {
		c.res.Unexpected = append(c.res.Unexpected, fmt.Sprintf("%s %s: %d %s", method, path, resp.StatusCode, strings.TrimSpace(string(data))))
	}
	return resp.StatusCode, data
}

// parallel runs f(i) for i in [0, n) on k goroutines.
func parallel(k, n int, f func(i int)) {
	var wg sync.WaitGroup
	next := make(chan int)
	for w := 0; w < k; w++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for i := range next {
				f(i)
			}
		}()
	}
	for i := 0; i < n; i++ {
		next <- i
	}
	close(next)
	wg.Wait()
}

// customer is who places order i.
func customer(i int) string { return fmt.Sprintf("cust-%04d", i%600) }

// RunHTTP drives the platform over loopback HTTP.
func RunHTTP(clients, orders int) (HTTPResult, error) {
	res := HTTPResult{Clients: clients, Orders: orders, ByStatus: map[int]int{}, Latency: map[string][]float64{},
		Final: map[string]int{}, GaveUp: map[string]int{}, CouponUsed: map[string]int{}, CouponDelivered: map[string]int{}, CouponLimit: 40}
	clock := fd.NewManualClock(fd.Epoch)
	gw := fd.NewFakeGateway()
	gw.Plan = RushGatewayPlan
	m := fd.NewMetrics()
	p := fd.NewPlatform(fd.PlatformConfig{Engine: fd.DefaultEngineConfig(), Cache: fd.DefaultCacheConfig(), Clock: clock,
		Metrics: m, Gateway: gw})
	for _, c := range fd.DefaultCities() {
		c.Restaurants, c.Riders = 100, 150
		e := p.LaunchCity(c)
		e.Coupons.Add(fd.Coupon{Code: "FLASH100", PercentOff: 100, MaxDiscount: 10000, MinOrder: 10000, TotalLimit: res.CouponLimit})
	}
	svc := fd.NewService(fd.ServiceConfig{Platform: p, Clock: clock, ShedLimit: 100000, TrackRate: 0.2, TrackBurst: 2})
	srv := httptest.NewServer(svc.Handler())
	defer srv.Close()
	tr := &http.Transport{MaxIdleConnsPerHost: 2 * clients, MaxIdleConns: 2 * clients}
	defer tr.CloseIdleConnections()
	c := &client{base: srv.URL, hc: &http.Client{Transport: tr, Timeout: 30 * time.Second}, res: &res}

	// open restaurants per city
	codes := p.Codes()
	var rests []fd.Restaurant
	for _, code := range codes {
		e, _ := p.Engine(code)
		for _, r := range p.SortedRestaurants(code) {
			if last := r.Menu[len(r.Menu)-1]; last.Stock > 0 {
				e.SetupLimited(r.ID, last.ID, 2) // scarce, so the sold-out path runs
			}
			if r.OpenAt(fd.Epoch) {
				rests = append(rests, r)
			}
		}
	}
	// riders start where the seed put them (the index forgets riders that
	// stop pinging, so read the positions before the clock moves)
	var riders []string
	riderPos := map[string]fd.Point{}
	for _, code := range codes {
		e, _ := p.Engine(code)
		for i := 1; i <= 150; i++ {
			id := fmt.Sprintf("%s-d%04d", code, i)
			if pos, ok := e.Riders.Get(id); ok {
				riders = append(riders, id)
				riderPos[id] = pos.Loc
			}
		}
	}
	tick := func(d time.Duration, steps int) {
		for i := 0; i < steps; i++ {
			clock.Advance(d)
			p.Tick()
		}
	}
	start := time.Now()

	// phase 1: customers browse, quote and order (10% send the POST twice)
	orderIDs := make([]string, orders)
	parallel(clients, orders, func(i int) {
		r := rests[(i*7)%len(rests)]
		drop := fd.Offset(r.Loc, 0.8+float64(i%5)*0.3, 0.4)
		cust := customer(i)
		c.do("search", "GET", fmt.Sprintf("/v1/restaurants/search?city=%s&lat=%.5f&lng=%.5f&q=%s", strings.ToLower(r.City), drop.Lat, drop.Lng,
			strings.Fields(r.Cuisines[0])[0]), nil, nil, 200)
		c.do("menu", "GET", "/v1/restaurants/"+r.ID+"/menu", nil, nil, 200)
		lines := []fd.Line{{ItemID: r.Menu[i%len(r.Menu)].ID, Qty: 1 + i%2}}
		if last := r.Menu[len(r.Menu)-1]; last.Stock > 0 && i%3 == 0 {
			lines = append(lines, fd.Line{ItemID: last.ID, Qty: 1})
		}
		req := map[string]any{"customer_id": cust, "restaurant_id": r.ID, "items": lines, "drop": drop}
		if i%3 != 2 {
			req["coupon"] = "FLASH100"
		}
		c.do("quote", "POST", "/v1/quote", req, nil, 200, 422)
		key := fmt.Sprintf("ord-%05d", i)
		for attempt := 0; attempt < 3; attempt++ {
			st, body := c.do("place_order", "POST", "/v1/orders", req, map[string]string{"Idempotency-Key": key}, 201, 409, 422)
			var o fd.Order
			_ = json.Unmarshal(body, &o)
			if st == 201 {
				c.mu.Lock()
				res.Created++
				c.mu.Unlock()
				orderIDs[i] = o.ID
				if i%10 == 0 { // a client retry after a lost response: same key, same order
					st2, body2 := c.do("place_order", "POST", "/v1/orders", req, map[string]string{"Idempotency-Key": key}, 200)
					var o2 fd.Order
					_ = json.Unmarshal(body2, &o2)
					c.mu.Lock()
					res.Replays++
					if st2 != 200 || o2.ID != o.ID {
						res.ReplayMismatch++
					}
					c.mu.Unlock()
				}
				return
			}
			// sold out or coupon refused: drop that part and try again
			code := ""
			var e struct{ Code string }
			if json.Unmarshal(body, &e) == nil {
				code = e.Code
			}
			c.mu.Lock()
			switch code {
			case "sold_out":
				res.SoldOutRetries++
				req["items"] = lines[:1]
			case "coupon_exhausted", "coupon_already_used", "coupon_invalid":
				res.CouponRetries++
				delete(req, "coupon")
			default:
				res.GaveUp[code]++
				c.mu.Unlock()
				return
			}
			c.mu.Unlock()
			key += "r"
		}
		c.mu.Lock()
		res.GaveUp["retries_used_up"]++
		c.mu.Unlock()
	})
	tick(5*time.Second, 24) // payments, retries with backoff (2 minutes)

	// phase 2: tablets accept (92%), reject (4%) or stay silent (4%)
	ids := make([]string, len(rests))
	for i, r := range rests {
		ids[i] = r.ID
	}
	tablet := func(action func(rid string, o fd.Order)) {
		parallel(clients, len(ids), func(i int) {
			_, body := c.do("tablet_orders", "GET", "/v1/restaurants/"+ids[i]+"/orders", nil, nil, 200)
			var list struct{ Orders []fd.Order }
			_ = json.Unmarshal(body, &list)
			for _, o := range list.Orders {
				action(ids[i], o)
			}
		})
	}
	tablet(func(rid string, o fd.Order) {
		if o.State != fd.Placed {
			return
		}
		switch h := Hash01("tablet|" + o.ID); {
		case h < 0.04:
		case h < 0.08:
			c.do("tablet_action", "POST", "/v1/restaurants/"+rid+"/orders/"+o.ID+"/reject", map[string]string{"reason": "out of stock"}, nil, 200)
		default:
			c.do("tablet_action", "POST", "/v1/restaurants/"+rid+"/orders/"+o.ID+"/accept", map[string]float64{"prep_minutes": 12}, nil, 200)
		}
	})
	tick(10*time.Second, 19) // silent tablets pass the 3 minute acceptance window
	tablet(func(rid string, o fd.Order) {
		if o.State == fd.Preparing {
			c.do("tablet_action", "POST", "/v1/restaurants/"+rid+"/orders/"+o.ID+"/ready", nil, nil, 200)
		}
	})

	// phase 3: rounds of rider pings, dispatch, pickups and deliveries,
	// with customers polling the tracking API
	var posMu sync.Mutex
	seq := int64(1)
	for round := 0; round < 40 && nonTerminal(p) > 0; round++ {
		res.Rounds++
		seq += 10
		s := seq
		parallel(clients, len(riders), func(i int) {
			id := riders[i]
			posMu.Lock()
			at := riderPos[id]
			posMu.Unlock()
			c.do("rider_location", "POST", "/v1/riders/"+id+"/location", map[string]any{"lat": at.Lat, "lng": at.Lng, "seq": s}, nil, 200)
		})
		tick(10*time.Second, 3) // one dispatch window
		parallel(clients, len(riders), func(i int) {
			id := riders[i]
			_, body := c.do("rider_assignments", "GET", "/v1/riders/"+id+"/assignments", nil, nil, 200)
			var t struct{ Tasks []fd.RiderTask }
			_ = json.Unmarshal(body, &t)
			n := int64(1)
			for _, task := range t.Tasks {
				n++
				c.do("rider_location", "POST", "/v1/riders/"+id+"/location", map[string]any{"lat": task.Pickup.Lat, "lng": task.Pickup.Lng, "seq": s + n}, nil, 200)
				c.do("rider_action", "POST", "/v1/riders/"+id+"/orders/"+task.OrderID+"/pickup", nil, nil, 200, 409)
			}
			for _, task := range t.Tasks {
				n++
				c.do("rider_location", "POST", "/v1/riders/"+id+"/location", map[string]any{"lat": task.Drop.Lat, "lng": task.Drop.Lng, "seq": s + n}, nil, 200)
				c.do("rider_action", "POST", "/v1/riders/"+id+"/orders/"+task.OrderID+"/deliver", nil, nil, 200, 409)
				posMu.Lock()
				riderPos[id] = task.Drop
				posMu.Unlock()
			}
		})
		parallel(clients, orders/4, func(i int) {
			k := (i*4 + round) % orders
			id := orderIDs[k]
			if id == "" {
				return
			}
			polls := 1
			if i%8 == 0 {
				polls = 4 // an impatient app: the bucket allows a burst of 2
			}
			for p := 0; p < polls; p++ {
				st, _ := c.do("track", "GET", "/v1/orders/"+id+"/track?customer_id="+customer(k), nil, nil, 200, 429)
				if st == 429 {
					c.mu.Lock()
					res.RateLimited++
					c.mu.Unlock()
				}
			}
		})
		if round >= 30 {
			tick(time.Minute, 50) // the rest wait for the no-rider timeout and are refunded
		}
	}
	tick(5*time.Second, 24) // last refunds
	res.Elapsed = time.Since(start)
	res.RPS = float64(res.Requests) / res.Elapsed.Seconds()

	// server-side checks
	var delivered fd.Money
	for _, code := range codes {
		e, _ := p.Engine(code)
		for _, o := range e.Orders() {
			if !o.Terminal() {
				res.NonTerminal++
				continue
			}
			label := string(o.State)
			if o.State == fd.Cancelled {
				label = "cancelled_no_charge"
			}
			res.Final[label]++
			if o.State == fd.Delivered {
				delivered += o.Quote.Total
				if o.Quote.Coupon == "FLASH100" {
					res.CouponDelivered[code]++
				}
			}
		}
		res.CouponUsed[code] = e.Coupons.Used("FLASH100")
		initial, left, held := e.Inv.Totals()
		if left < 0 || initial != left+held {
			res.Oversold += abs(initial-left-held) + max(0, -left)
		}
	}
	g := gw.Totals()
	res.DoubleCharged, res.Captured, res.Refunded = g.DoubleCharged, g.Captured, g.Refunded
	res.MoneyBalanced = g.Captured-g.Refunded == delivered
	text, err := get(c.hc, srv.URL+"/metrics")
	if err != nil {
		return res, err
	}
	for _, line := range strings.Split(text, "\n") {
		name, v, ok := sample(line)
		if !ok {
			continue
		}
		switch {
		case strings.HasPrefix(name, "orders_placed_total{"):
			res.MetricPlaced += v
		case strings.HasPrefix(name, "http_requests_total{"):
			res.MetricRequests += v
		}
	}
	return res, nil
}

func abs(x int) int {
	if x < 0 {
		return -x
	}
	return x
}

func nonTerminal(p *fd.Platform) int {
	n := 0
	for _, code := range p.Codes() {
		e, _ := p.Engine(code)
		for _, c := range e.InFlight() {
			n += c
		}
	}
	return n
}

func get(hc *http.Client, url string) (string, error) {
	resp, err := hc.Get(url)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	b, err := io.ReadAll(resp.Body)
	return string(b), err
}

func sample(line string) (string, float64, bool) {
	if line == "" || strings.HasPrefix(line, "#") {
		return "", 0, false
	}
	i := strings.LastIndex(line, " ")
	if i < 0 {
		return "", 0, false
	}
	var v float64
	_, err := fmt.Sscanf(line[i+1:], "%g", &v)
	return line[:i], v, err == nil
}

// Check returns an error if anything does not add up.
func (r HTTPResult) Check() error {
	var problems []string
	add := func(format string, a ...any) { problems = append(problems, fmt.Sprintf(format, a...)) }
	if len(r.Unexpected) > 0 {
		add("%d unexpected responses, first: %s", len(r.Unexpected), r.Unexpected[0])
	}
	if r.NonTerminal > 0 {
		add("%d orders left in a non-terminal state", r.NonTerminal)
	}
	if r.DoubleCharged > 0 {
		add("%d orders charged twice", r.DoubleCharged)
	}
	if !r.MoneyBalanced {
		add("captured %d - refunded %d does not equal the delivered orders", r.Captured, r.Refunded)
	}
	for city, u := range r.CouponUsed {
		if u > r.CouponLimit || u != r.CouponDelivered[city] {
			add("%s: coupon used %d (limit %d), on delivered orders %d", city, u, r.CouponLimit, r.CouponDelivered[city])
		}
	}
	if r.Oversold != 0 {
		add("%d limited portions unaccounted for (oversold)", r.Oversold)
	}
	if r.ReplayMismatch > 0 {
		add("%d duplicate POSTs did not return the first order", r.ReplayMismatch)
	}
	if int(r.MetricPlaced) != r.Created {
		add("client created %d orders, orders_placed_total says %.0f", r.Created, r.MetricPlaced)
	}
	if int(r.MetricRequests) != r.Requests {
		add("client sent %d requests, http_requests_total says %.0f", r.Requests, r.MetricRequests)
	}
	total := 0
	for _, n := range r.Final {
		total += n
	}
	if total != r.Created {
		add("%d orders created, %d finished", r.Created, total)
	}
	if len(problems) > 0 {
		return fmt.Errorf("%s", strings.Join(problems, "; "))
	}
	return nil
}

// LatencyLines formats per-API latency of the real run.
func (r HTTPResult) LatencyLines() string {
	routes := make([]string, 0, len(r.Latency))
	for k := range r.Latency {
		routes = append(routes, k)
	}
	sort.Strings(routes)
	out := fmt.Sprintf("  %-18s %8s %9s %9s %9s\n", "api", "requests", "p50 ms", "p95 ms", "p99 ms")
	for _, k := range routes {
		xs := r.Latency[k]
		out += fmt.Sprintf("  %-18s %8d %9.2f %9.2f %9.2f\n", k, len(xs), fd.Percentile(xs, 50), fd.Percentile(xs, 95), fd.Percentile(xs, 99))
	}
	return out
}
