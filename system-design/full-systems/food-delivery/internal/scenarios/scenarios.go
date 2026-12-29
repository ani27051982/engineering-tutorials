// Package scenarios holds the deterministic scripts behind the worked
// examples, the failure drills and the regression golden files. cmd/golden
// writes their output to tests/regression/golden, cmd/demo prints it, and
// the regression tests run them again and compare, so the three can never
// drift apart.
//
// Every scenario runs the real code of the lesson on a virtual clock.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"fmt"
	"math"
	"sort"
	"sync"
	"time"

	fd "tutorials/system-design/full-systems/food-delivery"
	"tutorials/system-design/full-systems/food-delivery/internal/sim"
)

// Golden maps a golden-file name (without .json) to the value stored in it.
type Golden map[string]any

// Examples are the worked examples, in README order.
var Examples = []string{"search_and_menu", "cart_pricing", "order_saga", "consistency_races", "dispatch_batching",
	"eta_and_tracking", "failure_drills"}

// All runs every scenario, the simulations included.
func All() Golden {
	g := ExampleScenarios()
	for k, v := range Simulations() {
		g[k] = v
	}
	return g
}

// ExampleScenarios runs the worked examples only (fast).
func ExampleScenarios() Golden {
	return Golden{
		"search_and_menu":   SearchAndMenu(),
		"cart_pricing":      CartPricing(),
		"order_saga":        OrderSaga(),
		"consistency_races": ConsistencyRaces(),
		"dispatch_batching": DispatchBatching(),
		"eta_and_tracking":  ETAAndTracking(),
		"failure_drills":    FailureDrills(),
	}
}

// Simulations runs the load-test simulations.
func Simulations() Golden {
	var rush []sim.RushResult
	for _, c := range sim.RushConfigs() {
		rush = append(rush, sim.RunRush(c))
	}
	var api []sim.APIResult
	for _, c := range sim.APIConfigs() {
		api = append(api, sim.RunAPI(c))
	}
	var shed []sim.ShedResult
	for _, c := range sim.ShedConfigs() {
		shed = append(shed, sim.RunShed(c))
	}
	var part []sim.PartResult
	for _, c := range sim.PartConfigs() {
		part = append(part, sim.RunPartition(c))
	}
	return Golden{
		"dinner_rush_simulation": map[string]any{
			"workload": "one city, 19:00 to 21:30 IST on a 10 s virtual step: orders ramp from 15 to 60 a minute by 19:20, hold, and fall back by 20:30; " +
				"400 restaurants (Zipf 0.6 popularity), kitchens slow down with load, 2% of tablets offline, 2% of orders rejected, 1% of payments declined, " +
				"3% time out once; riders 16 to 22 km/h, silent for 15 min after 0.25% of assignments and of pickups; 12% use a coupon; " +
				"30% of orders at a restaurant with a limited dish add it",
			"results": rush},
		"api_latency_simulation": map[string]any{
			"workload": "4,000 requests/s for 60 s over 8 API nodes; mix 50% menu, 20% search, 20% tracking, 6% quote, 4% place order; " +
				"database pool 20 connections, 30 ms a query (x5 for 1%); one viral restaurant takes about 11.5% of menu reads; menu TTL 10 s",
			"results": api},
		"shedding_simulation": map[string]any{
			"workload": "one node, 32 workers, limit 128 in flight; 30 s at 0.9x and 2x capacity; critical = place order, tablet and rider actions; " +
				"normal = search, menu, tracking; optional = recommendations; a request older than 2 s is useless to its client",
			"results": shed},
		"partition_simulation": map[string]any{
			"workload": "rider location ingestion in one city: 20,000 riders, 35% in 3 hotspots, a ping every 5 s for 60 s, 1% arrive late; 16 shards",
			"results":  part,
			"launch":   sim.RunLaunch()},
	}
}

// ---------------------------------------------------------------------------
// The demo city: a handful of hand-made restaurants around one customer.

// Home is the customer's location in the worked examples (Koramangala,
// Bengaluru).
var Home = fd.Point{Lat: 12.9352, Lng: 77.6245}

func p6(p fd.Point) fd.Point {
	return fd.Point{Lat: math.Round(p.Lat*1e6) / 1e6, Lng: math.Round(p.Lng*1e6) / 1e6}
}

// DemoRestaurants are the restaurants of the worked examples.
func DemoRestaurants() []fd.Restaurant {
	mk := func(id, name string, north, east float64, cuisines []string, open, close int, radius, prep, rating float64, menu ...fd.MenuItem) fd.Restaurant {
		return fd.Restaurant{ID: id, Name: name, City: "Bengaluru", Loc: p6(fd.Offset(Home, north, east)), Cuisines: cuisines,
			OpenMin: open, CloseMin: close, RadiusKm: radius, PrepMin: prep, Rating: rating, Menu: menu}
	}
	return []fd.Restaurant{
		mk("blr-r1", "Spice Route Biryani", 0.5, 0.3, []string{"biryani", "north indian"}, 660, 1410, 7, 15, 4.4,
			fd.MenuItem{ID: "i01", Name: "Chicken Dum Biryani", Price: 32900},
			fd.MenuItem{ID: "i02", Name: "Paneer Biryani", Price: 27900, Veg: true},
			fd.MenuItem{ID: "i03", Name: "Raita", Price: 4900, Veg: true},
			fd.MenuItem{ID: "i04", Name: "Chef's Special Thali (limited)", Price: 34900, Stock: 3}),
		mk("blr-r2", "Dosa Corner", -1.2, 0.8, []string{"south indian"}, 420, 1350, 5, 10, 4.6,
			fd.MenuItem{ID: "i01", Name: "Masala Dosa", Price: 12900, Veg: true},
			fd.MenuItem{ID: "i02", Name: "Idli Vada", Price: 9900, Veg: true},
			fd.MenuItem{ID: "i03", Name: "Filter Coffee", Price: 4900, Veg: true}),
		mk("blr-r3", "Wok Express", 2.0, -1.5, []string{"chinese"}, 720, 1380, 6, 18, 4.1,
			fd.MenuItem{ID: "i01", Name: "Hakka Noodles", Price: 19900, Veg: true},
			fd.MenuItem{ID: "i02", Name: "Chilli Paneer", Price: 22900, Veg: true},
			fd.MenuItem{ID: "i03", Name: "Chicken Biryani Bowl", Price: 21900}),
		mk("blr-r4", "Late Night Rolls", 0.9, 1.9, []string{"rolls"}, 1080, 1560, 5, 8, 4.0,
			fd.MenuItem{ID: "i01", Name: "Egg Roll", Price: 9900},
			fd.MenuItem{ID: "i02", Name: "Paneer Tikka Roll", Price: 13900, Veg: true}),
		mk("blr-r5", "Morning Bakes", -0.4, -0.6, []string{"bakery", "breakfast"}, 420, 960, 5, 6, 4.7,
			fd.MenuItem{ID: "i01", Name: "Butter Croissant", Price: 8900, Veg: true}),
		mk("blr-r6", "Hill View Biryani House", 6.5, 0, []string{"biryani"}, 660, 1410, 5, 20, 4.8,
			fd.MenuItem{ID: "i01", Name: "Mutton Biryani", Price: 38900}),
	}
}

type world struct {
	clock  *fd.ManualClock
	gw     *fd.FakeGateway
	cat    *fd.Catalogue
	e      *fd.Engine
	riders map[string]fd.Point
	seq    int64
}

func newWorld(cfg fd.EngineConfig) *world {
	w := &world{clock: fd.NewManualClock(fd.Epoch), gw: fd.NewFakeGateway(), cat: fd.NewCatalogue(8), riders: map[string]fd.Point{}}
	for _, r := range DemoRestaurants() {
		w.cat.Add(r)
	}
	w.e = fd.NewEngine("Bengaluru", "blr", cfg, fd.EngineDeps{Catalogue: w.cat, Gateway: w.gw, Clock: w.clock})
	w.e.Coupons.Add(fd.Coupon{Code: "WELCOME50", PercentOff: 50, MaxDiscount: 10000, MinOrder: 14900, TotalLimit: 1000, PerCustomer: 1})
	w.e.Coupons.Add(fd.Coupon{Code: "DINNER20", PercentOff: 20, MaxDiscount: 6000, MinOrder: 24900, TotalLimit: 200})
	w.e.SetupLimited("blr-r1", "i04", 3)
	return w
}

func (w *world) rider(id string, p fd.Point) {
	w.riders[id] = p
	w.e.RegisterRider(id, p)
}

// step advances the clock in 10 s steps, riders pinging, timers ticking.
func (w *world) step(d time.Duration, silent ...string) {
	quiet := map[string]bool{}
	for _, s := range silent {
		quiet[s] = true
	}
	for t := time.Duration(0); t < d; t += 10 * time.Second {
		w.clock.Advance(10 * time.Second)
		w.seq++
		for _, id := range sortedKeys(w.riders) {
			if !quiet[id] {
				_, _ = w.e.Location(id, w.riders[id], w.seq)
			}
		}
		w.e.Tick()
	}
}

func (w *world) at() string { return "t+" + fmtDur(w.clock.Now().Sub(fd.Epoch)) }

func fmtDur(d time.Duration) string {
	s := int(d.Seconds())
	return fmt.Sprintf("%dm%02ds", s/60, s%60)
}

func sortedKeys[V any](m map[string]V) []string {
	out := make([]string, 0, len(m))
	for k := range m {
		out = append(out, k)
	}
	sort.Strings(out)
	return out
}

func r2(v float64) float64 { return math.Round(v*100) / 100 }

func errText(err error) string {
	if err == nil {
		return "ok"
	}
	return err.Error()
}

func history(o fd.Order) []string {
	var out []string
	for _, t := range o.History {
		s := fmt.Sprintf("t+%s %s -> %s", fmtDur(time.Duration(t.AtSec*float64(time.Second))), t.From, t.To)
		if t.Reason != "" {
			s += " (" + t.Reason + ")"
		}
		out = append(out, s)
	}
	return out
}

func events(e *fd.Engine, orderID string) []string {
	var out []string
	for _, ev := range e.Outbox.Pending(100000) {
		if ev.OrderID == orderID {
			out = append(out, ev.Type)
		}
	}
	return out
}

// ---------------------------------------------------------------------------
// 1. Search and menu.

// SearchAndMenu searches near Home at 19:00 and walks the menu cache.
func SearchAndMenu() map[string]any {
	w := newWorld(fd.DefaultEngineConfig())
	now := w.clock.Now()
	res, st := w.cat.Search("Bengaluru", Home, "biryani", now, 10, w.e.ETA)
	all, stAll := w.cat.Search("Bengaluru", Home, "", now, 10, w.e.ETA)
	late, _ := w.cat.Search("Bengaluru", Home, "", now.Add(5*time.Hour+30*time.Minute), 10, w.e.ETA) // 00:30
	names := func(rs []fd.SearchResult) []string {
		var out []string
		for _, r := range rs {
			out = append(out, r.Name)
		}
		return out
	}

	// menu cache: TTL 60 s, 30 s stale, coalescing, hot keys at 20 reads a second
	cache := fd.NewMenuCache(fd.DefaultCacheConfig())
	loads := 0
	load := func() []byte { loads++; return []byte(fmt.Sprintf("menu v%d", loads)) }
	var steps []map[string]any
	read := func(label string, at time.Duration) {
		t := fd.Epoch.Add(at)
		val, out, fl, leader := cache.Lookup("blr-r1", t)
		if leader {
			v := load()
			cache.Complete("blr-r1", v, nil, t, fl)
			if out == fd.Miss {
				val = v
			}
		}
		steps = append(steps, map[string]any{"at": "t+" + fmtDur(at), "read": label, "outcome": string(out), "served": string(val), "database_loads": loads})
	}
	read("first read", 0)
	read("again", 20*time.Second)
	read("after the TTL", 75*time.Second)
	read("right after", 76*time.Second)
	cache.Invalidate("blr-r1")
	read("after the thali sold out (invalidated)", 80*time.Second)
	read("long after", 5*time.Minute)

	// coalescing: 50 readers of a cold key while the load runs
	cold := fd.NewMenuCache(fd.DefaultCacheConfig())
	_, out0, fl, _ := cold.Lookup("blr-r2", fd.Epoch)
	coalesced := 0
	for i := 0; i < 49; i++ {
		if _, o, _, _ := cold.Lookup("blr-r2", fd.Epoch); o == fd.Coalesced {
			coalesced++
		}
	}
	cold.Complete("blr-r2", []byte("menu"), nil, fd.Epoch, fl)

	// hot key on one API node: 25 reads in one second make it hot; the
	// next reads are answered from the node's own memory (L1)
	hc := fd.NewMenuCache(fd.DefaultCacheConfig())
	node := hc.NewNode()
	l1, l2 := 0, 0
	for i := 0; i < 60; i++ {
		t := fd.Epoch.Add(time.Duration(i) * 40 * time.Millisecond)
		if _, ok := node.ReadNear("blr-r1", t); ok {
			l1++
			continue
		}
		v, o, f, leader := hc.Lookup("blr-r1", t)
		l2++
		if leader {
			v = []byte("menu")
			hc.Complete("blr-r1", v, nil, t, f)
		}
		_ = o
		node.Keep("blr-r1", v, t)
	}

	return map[string]any{
		"customer":         Home,
		"customer_cell":    fd.Cell(Home),
		"local_time":       "19:00 IST",
		"query_biryani":    map[string]any{"results": res, "stats": st},
		"query_everything": map[string]any{"names": names(all), "stats": stAll},
		"at_00_30":         names(late),
		"menu_cache_reads": steps,
		"coalescing":       map[string]any{"readers": 50, "first_outcome": string(out0), "coalesced": coalesced, "database_loads": 1},
		"hot_key_one_node": map[string]any{"reads": 60, "over_seconds": 2.4, "answered_from_l1": l1, "went_to_l2": l2, "hot_keys": node.HotKeys(fd.Epoch.Add(2400 * time.Millisecond))},
	}
}

// ---------------------------------------------------------------------------
// 2. Cart pricing.

// CartPricing prices carts: distance and surge, taxes, coupons.
func CartPricing() map[string]any {
	rs := DemoRestaurants()
	r1 := rs[0]
	cart := []fd.Line{{ItemID: "i01", Qty: 2}, {ItemID: "i03", Qty: 1}}
	near, _ := fd.PriceCart(&r1, cart, Home, 1, nil)
	far := p6(fd.Offset(r1.Loc, -4.0, 2.3))
	farQ, _ := fd.PriceCart(&r1, cart, far, fd.SurgeFor(36, 20), nil)
	welcome := fd.Coupon{Code: "WELCOME50", PercentOff: 50, MaxDiscount: 10000, MinOrder: 14900, TotalLimit: 1000, PerCustomer: 1}
	withCoupon, _ := fd.PriceCart(&r1, cart, Home, 1, &welcome)
	small, _ := fd.PriceCart(&r1, []fd.Line{{ItemID: "i03", Qty: 1}}, Home, 1, &welcome)
	var surge []map[string]any
	for _, ds := range [][2]int{{8, 10}, {12, 10}, {15, 10}, {20, 10}, {30, 10}, {60, 10}} {
		surge = append(surge, map[string]any{"orders_waiting_nearby": ds[0], "free_riders_nearby": ds[1], "surge": fd.SurgeFor(ds[0], ds[1])})
	}
	var fees []map[string]any
	for _, km := range []float64{1.0, 3.0, 3.1, 4.6, 6.9} {
		fees = append(fees, map[string]any{"km": km, "fee_paise": fd.DeliveryFee(km, 1), "fee_at_surge_1_5": fd.DeliveryFee(km, 1.5)})
	}
	return map[string]any{
		"restaurant":           r1.Name,
		"cart":                 "2 x Chicken Dum Biryani, 1 x Raita",
		"near_no_surge":        near,
		"far_with_surge":       farQ,
		"with_welcome50":       withCoupon,
		"coupon_below_minimum": small,
		"surge_table":          surge,
		"delivery_fee_table":   fees,
	}
}

// ---------------------------------------------------------------------------
// 3. The order saga, with its compensations.

// OrderSaga walks one order end to end, then the paths that compensate.
func OrderSaga() map[string]any {
	w := newWorld(fd.DefaultEngineConfig())
	r1 := DemoRestaurants()[0]
	w.rider("blr-d1", p6(fd.Offset(r1.Loc, 1.0, 0.5)))
	w.rider("blr-d2", p6(fd.Offset(r1.Loc, -2.5, -1.0)))
	w.gw.Plan = func(key string, attempt int) fd.GatewayOutcome {
		switch {
		case key == "blr-o000003:charge":
			return fd.OutcomeDecline
		case key == "blr-o000004:charge" && attempt == 1:
			return fd.OutcomeTimeoutAfterCharge
		}
		return fd.OutcomeOK
	}
	place := func(cust, key, coupon string, lines ...fd.Line) fd.Order {
		o, _, err := w.e.PlaceOrder(fd.PlaceRequest{CustomerID: cust, RestaurantID: "blr-r1", Lines: lines, Drop: Home, Coupon: coupon, IdempotencyKey: key})
		if err != nil {
			panic(err)
		}
		return o
	}
	var timeline []string
	note := func(s string) { timeline = append(timeline, w.at()+" "+s) }

	// A: the happy path
	a := place("cust-a", "k-a", "WELCOME50", fd.Line{ItemID: "i01", Qty: 1}, fd.Line{ItemID: "i04", Qty: 1})
	note("A placed: total " + fmt.Sprint(a.Quote.Total) + " paise, payment " + a.Payment + ", promised in " + fmt.Sprint(r2(a.ETA.Sub(a.PlacedAt).Minutes())) + " min")
	// B: restaurant rejects after payment; C: payment declined; D: gateway
	// times out after charging; E: customer cancels before paying
	b := place("cust-b", "k-b", "DINNER20", fd.Line{ItemID: "i02", Qty: 2})
	c := place("cust-c", "k-c", "", fd.Line{ItemID: "i04", Qty: 2})
	d := place("cust-d", "k-d", "", fd.Line{ItemID: "i01", Qty: 1})
	e := place("cust-e", "k-e", "", fd.Line{ItemID: "i03", Qty: 2})
	ce, _ := w.e.Cancel("cust-e", e.ID)
	note("E cancelled by the customer before any charge: payment " + ce.Payment)
	thaliAfterPlace, _ := w.e.Inv.Left("blr-r1", "i04")

	w.step(10 * time.Second)
	for _, o := range []fd.Order{a, b, c, d} {
		g, _ := w.e.Get(o.ID)
		note(fmt.Sprintf("%s after the first payment round: state %s, payment %s, attempts %d", g.ID, g.State, g.Payment, g.PayAttempts))
	}
	w.step(10 * time.Second) // D retries with the same key
	gd, _ := w.e.Get(d.ID)
	note(fmt.Sprintf("D retried with the same key: payment %s, attempts %d, charges at the gateway %d", gd.Payment, gd.PayAttempts, len(w.gw.ChargesFor(d.ID))))

	_, _ = w.e.Reject("blr-r1", b.ID, "kitchen closing early")
	note("B rejected by the restaurant after payment")
	w.step(10 * time.Second)
	gb, _ := w.e.Get(b.ID)
	note(fmt.Sprintf("B refund settled: state %s, payment %s", gb.State, gb.Payment))

	ga, _ := w.e.Accept("blr-r1", a.ID, 12)
	_, _ = w.e.Accept("blr-r1", d.ID, 12)
	note(fmt.Sprintf("A and D accepted (tablet says 12 min, the platform plans with its own estimate for this kitchen): expected ready at t+%s",
		fmtDur(ga.ExpectReady.Sub(fd.Epoch))))
	for ga.RiderID == "" && w.clock.Now().Before(ga.ExpectReady) {
		w.step(10 * time.Second)
		ga, _ = w.e.Get(a.ID)
	}
	gd, _ = w.e.Get(d.ID)
	note(fmt.Sprintf("A dispatched to %s, %d min before the food is ready (D batched with A: %v)", ga.RiderID,
		int(ga.ExpectReady.Sub(w.clock.Now()).Minutes()), ga.BundleWith == d.ID && gd.RiderID == ga.RiderID))
	rider := ga.RiderID
	for w.clock.Now().Before(ga.ExpectReady) {
		w.step(10 * time.Second)
	}
	_, _ = w.e.MarkReady("blr-r1", a.ID)
	_, _ = w.e.MarkReady("blr-r1", d.ID)
	note("A and D ready")
	w.riders[rider] = r1.Loc
	w.step(10 * time.Second)
	tasks, _ := w.e.Assignments(rider)
	for _, t := range tasks {
		_, _ = w.e.Pickup(rider, t.OrderID)
	}
	note(fmt.Sprintf("rider %s picked up %d order(s)", rider, len(tasks)))
	w.riders[rider] = Home
	travel := fd.TravelMinutes(r1.Loc, Home)
	w.step(time.Duration(math.Ceil(travel*6)) * 10 * time.Second)
	for _, t := range tasks {
		_, _ = w.e.Deliver(rider, t.OrderID)
	}
	ga, _ = w.e.Get(a.ID)
	note(fmt.Sprintf("A and D delivered: A took %.1f min (promised %.1f)", ga.History[len(ga.History)-1].AtSec/60, r2(ga.ETA.Sub(ga.PlacedAt).Minutes())))
	// a client retry of A's POST after a lost response
	again, replay, _ := w.e.PlaceOrder(fd.PlaceRequest{CustomerID: "cust-a", RestaurantID: "blr-r1", Lines: a.Lines, Drop: Home, Coupon: "WELCOME50", IdempotencyKey: "k-a"})
	thaliLeft, _ := w.e.Inv.Left("blr-r1", "i04")

	final := map[string]any{}
	for _, o := range []fd.Order{a, b, c, d, e} {
		g, _ := w.e.Get(o.ID)
		final[o.ID] = map[string]any{"state": g.State, "payment": g.Payment, "reason": g.Reason, "history": history(g), "events": events(w.e, o.ID)}
	}
	gt := w.gw.Totals()
	var delivered fd.Money
	for _, o := range w.e.Orders() {
		if o.State == fd.Delivered {
			delivered += o.Quote.Total
		}
	}
	return map[string]any{
		"orders": map[string]string{a.ID: "A happy path (WELCOME50, one limited thali)", b.ID: "B restaurant rejects after payment (DINNER20)",
			c.ID: "C payment declined (two limited thalis)", d.ID: "D gateway times out after charging", e.ID: "E customer cancels before paying"},
		"timeline":            timeline,
		"final":               final,
		"duplicate_post_of_a": map[string]any{"replay": replay, "same_order": again.ID == a.ID, "orders_in_system": len(w.e.Orders())},
		"thali_portions":      map[string]any{"start": 3, "after_placing_a_and_c": thaliAfterPlace, "at_the_end": thaliLeft},
		"coupons_in_use":      map[string]int{"WELCOME50": w.e.Coupons.Used("WELCOME50"), "DINNER20": w.e.Coupons.Used("DINNER20")},
		"gateway":             gt,
		"captured_minus_refunded_equals_delivered": gt.Captured-gt.Refunded == delivered,
	}
}

// ---------------------------------------------------------------------------
// 4. Consistency races: the bug and the fix.

// ConsistencyRaces shows check-then-act losing to concurrency, and the
// atomic versions holding.
func ConsistencyRaces() map[string]any {
	// coupon with 3 uses left, 5 checkouts that all read before any writes
	naive := &fd.NaiveCoupons{Limit: 3}
	var seen []int
	for i := 0; i < 5; i++ {
		u, ok := naive.Check()
		if ok {
			seen = append(seen, u)
		}
	}
	for _, u := range seen {
		naive.Commit(u)
	}
	fixed := fd.NewCoupons()
	fixed.Add(fd.Coupon{Code: "FLASH", PercentOff: 100, MaxDiscount: 10000, TotalLimit: 3})
	var outcomes []string
	for i := 0; i < 5; i++ {
		outcomes = append(outcomes, errText(fixed.Redeem("FLASH", fmt.Sprintf("cust-%d", i), fmt.Sprintf("o%d", i))))
	}
	// and under real concurrency: 500 goroutines, limit 100
	many := fd.NewCoupons()
	many.Add(fd.Coupon{Code: "RUSH", PercentOff: 10, MaxDiscount: 5000, TotalLimit: 100})
	var wg sync.WaitGroup
	var mu sync.Mutex
	ok := 0
	for i := 0; i < 500; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			if many.Redeem("RUSH", fmt.Sprintf("c%d", i), fmt.Sprintf("o%d", i)) == nil {
				mu.Lock()
				ok++
				mu.Unlock()
			}
		}(i)
	}
	wg.Wait()

	// the last portion
	ni := fd.NewNaiveInventory()
	ni.Set("blr-r1/i04", 1)
	s1 := ni.Check("blr-r1/i04")
	s2 := ni.Check("blr-r1/i04")
	ni.Commit("blr-r1/i04", s1, 1)
	ni.Commit("blr-r1/i04", s2, 1)
	inv := fd.NewInventory()
	inv.Set("blr-r1", "i04", 1)
	first := inv.Reserve("o1", "blr-r1", []fd.Line{{ItemID: "i04", Qty: 1}})
	second := inv.Reserve("o2", "blr-r1", []fd.Line{{ItemID: "i04", Qty: 1}})
	retry := inv.Reserve("o1", "blr-r1", []fd.Line{{ItemID: "i04", Qty: 1}}) // o1's own retry
	inv.Release("o1")
	afterCancel, _ := inv.Left("blr-r1", "i04")
	// all-or-nothing: a cart with 2 thalis when 1 is left takes nothing
	inv2 := fd.NewInventory()
	inv2.Set("blr-r1", "i04", 1)
	inv2.Set("blr-r1", "i01", 5)
	partial := inv2.Reserve("o3", "blr-r1", []fd.Line{{ItemID: "i01", Qty: 1}, {ItemID: "i04", Qty: 2}})
	biryaniLeft, _ := inv2.Left("blr-r1", "i01")

	// payment retries: a new key per attempt charges twice
	gw := fd.NewFakeGateway()
	gw.Plan = func(key string, attempt int) fd.GatewayOutcome {
		if attempt == 1 {
			return fd.OutcomeTimeoutAfterCharge
		}
		return fd.OutcomeOK
	}
	_, _, e1 := gw.Charge("o-bug", "attempt-1", 50000)
	_, _, e2 := gw.Charge("o-bug", "attempt-2", 50000)
	_, _, e3 := gw.Charge("o-fix", "o-fix:charge", 50000)
	id4, _, e4 := gw.Charge("o-fix", "o-fix:charge", 50000)
	return map[string]any{
		"coupon_check_then_act": map[string]any{"limit": 3, "checkouts": 5, "passed_the_check": len(seen), "redemptions": naive.Redemptions,
			"counter_says": naive.Counter()},
		"coupon_atomic":                map[string]any{"limit": 3, "outcomes": outcomes, "used": fixed.Used("FLASH")},
		"coupon_atomic_500_goroutines": map[string]any{"limit": 100, "succeeded": ok, "used": many.Used("RUSH"), "active_redemptions": many.ActiveRedemptions("RUSH")},
		"last_portion_check_then_act":  map[string]any{"portions": 1, "both_saw": []int{s1, s2}, "sold": ni.Sold["blr-r1/i04"]},
		"last_portion_atomic": map[string]any{"first": errText(first), "second": errText(second), "retry_of_first": errText(retry),
			"left_after_first_cancels": afterCancel},
		"all_or_nothing_cart":     map[string]any{"result": errText(partial), "biryani_left": biryaniLeft},
		"payment_new_key_per_try": map[string]any{"first": errText(e1), "second": errText(e2), "charges": len(gw.ChargesFor("o-bug"))},
		"payment_order_key":       map[string]any{"first": errText(e3), "retry": errText(e4), "charge_id": id4, "charges": len(gw.ChargesFor("o-fix"))},
	}
}

// ---------------------------------------------------------------------------
// 5. Dispatch: greedy against batched, and stacking.

// DispatchBatching assigns three jobs to three riders both ways and stacks
// two orders from one restaurant.
func DispatchBatching() map[string]any {
	now := fd.Epoch
	rs := DemoRestaurants()
	jobs := []fd.Job{
		{ID: "J1", Orders: []string{"o1"}, Pick: rs[0].Loc, ReadyAt: now.Add(4 * time.Minute), Drops: []fd.Point{Home}},
		{ID: "J2", Orders: []string{"o2"}, Pick: rs[1].Loc, ReadyAt: now.Add(3 * time.Minute), Drops: []fd.Point{Home}},
		{ID: "J3", Orders: []string{"o3"}, Pick: rs[2].Loc, ReadyAt: now.Add(9 * time.Minute), Drops: []fd.Point{Home}},
	}
	riders := []fd.FreeRider{
		{ID: "R1", Loc: p6(fd.Offset(rs[0].Loc, -0.6, 0.1))}, // between Spice Route and Dosa Corner
		{ID: "R2", Loc: p6(fd.Offset(rs[0].Loc, 1.0, -0.3))}, // north of Spice Route
		{ID: "R3", Loc: p6(fd.Offset(rs[2].Loc, -1.5, 0.3))},
	}
	cfg := fd.DefaultDispatch()
	var matrix []map[string]any
	for _, r := range riders {
		row := map[string]any{"rider": r.ID}
		for _, j := range jobs {
			c := cfg.Cost(r, j, now)
			row[j.ID] = map[string]float64{"travel": r2(c.TravelMin), "rider_idle": r2(c.IdleMin), "food_waits": r2(c.FoodWaitMin), "cost": r2(c.Cost)}
		}
		matrix = append(matrix, row)
	}
	summ := func(as []fd.Assignment) map[string]any {
		total := 0.0
		var pairs []string
		for _, a := range as {
			total += a.Cost.Cost
			pairs = append(pairs, fmt.Sprintf("%s -> %s (%.2f)", a.Job.ID, a.Rider, a.Cost.Cost))
		}
		return map[string]any{"assignments": pairs, "total_cost": r2(total)}
	}
	greedy := fd.GreedyDispatch()
	g := greedy.Assign(jobs, riders, now)
	b := cfg.Assign(jobs, riders, now)

	// stacking: two orders from Spice Route to nearby homes, ready 2 min apart,
	// and one going the other way
	in := []fd.JobInput{
		{OrderID: "o10", RestaurantID: "blr-r1", Pick: rs[0].Loc, Drop: Home, ReadyAt: now.Add(5 * time.Minute)},
		{OrderID: "o11", RestaurantID: "blr-r1", Pick: rs[0].Loc, Drop: p6(fd.Offset(Home, -0.6, 0.4)), ReadyAt: now.Add(7 * time.Minute)},
		{OrderID: "o12", RestaurantID: "blr-r1", Pick: rs[0].Loc, Drop: p6(fd.Offset(rs[0].Loc, 3.5, 1.0)), ReadyAt: now.Add(6 * time.Minute)},
	}
	stacked := cfg.Stack(in)
	var sj []map[string]any
	for _, j := range stacked {
		sj = append(sj, map[string]any{"job": j.ID, "orders": j.Orders, "ready_at": "t+" + fmtDur(j.ReadyAt.Sub(now))})
	}
	return map[string]any{
		"weights":     map[string]float64{"rider_idle_per_min": cfg.IdleWeight, "food_waiting_per_min": cfg.FoodWaitWeight, "max_idle_min": cfg.MaxIdleMin},
		"cost_matrix": matrix,
		"greedy":      summ(g),
		"batched":     summ(b),
		"stacking":    sj,
	}
}

// ---------------------------------------------------------------------------
// 6. ETA and tracking.

// ETAAndTracking learns one kitchen's real preparation time, shows the
// promise before and after, then long-polls and rate-limits tracking.
func ETAAndTracking() map[string]any {
	r := DemoRestaurants()[2] // Wok Express declares 18 min
	m := fd.NewETAModel(true)
	var learn []map[string]any
	actual := []float64{26, 24, 27, 25, 26, 24, 25, 26}
	for i, a := range actual {
		before := m.PrepEstimate(&r)
		m.ObservePrep(&r, a)
		learn = append(learn, map[string]any{"order": i + 1, "estimate_before": r2(before), "actual": a, "estimate_after": r2(m.PrepEstimate(&r))})
	}
	fixed := fd.NewETAModel(false)
	promise := map[string]any{
		"declared_prep_min":    r.PrepMin,
		"promise_declared_min": r2(fixed.PredictMinutes(&r, Home)),
		"promise_learned_min":  r2(m.PredictMinutes(&r, Home)),
		"parts_learned":        map[string]float64{"accept": fd.AcceptAllowanceMin, "prep": r2(m.PrepEstimate(&r)), "travel": r2(fd.TravelMinutes(r.Loc, Home)), "handoff": fd.HandoffMin},
	}
	// calibration: the same 8 deliveries judged against both promises
	cd, cl := fd.NewCalibration(nil), fd.NewCalibration(nil)
	travel := fd.TravelMinutes(r.Loc, Home)
	for _, a := range actual {
		got := fd.AcceptAllowanceMin + a + travel + fd.HandoffMin
		cd.Record(fixed.PredictMinutes(&r, Home), got)
		cl.Record(m.PredictMinutes(&r, Home), got)
	}
	// the global bias correction (an EWMA of what the formula misses)
	bm := fd.NewETAModel(true)
	var bias []float64
	for i := 1; i <= 200; i++ {
		bm.ObserveDelivery(30, 33) // riders are 3 minutes slower than the model
		if i%40 == 0 {
			bias = append(bias, r2(bm.Bias()))
		}
	}

	// tracking: a long-poll wakes on change; polling too fast gets 429
	w := newWorld(fd.DefaultEngineConfig())
	o, _, _ := w.e.PlaceOrder(fd.PlaceRequest{CustomerID: "cust-t", RestaurantID: "blr-r2", Lines: []fd.Line{{ItemID: "i01", Qty: 1}}, Drop: Home, IdempotencyKey: "t1"})
	ch, ver, _ := w.e.Watch(o.ID)
	w.step(10 * time.Second) // payment captured: version bumps, the watcher wakes
	woke := false
	select {
	case <-ch:
		woke = true
	default:
	}
	tv, _ := w.e.Track(o.ID)
	tb := fd.NewTokenBucket(0.2, 2, w.clock)
	var polls []string
	for i := 0; i < 4; i++ {
		ok, wait := tb.Allow("cust-t")
		polls = append(polls, fmt.Sprintf("poll %d at %s: allowed %v, retry after %s", i+1, w.at(), ok, wait.Round(time.Second)))
	}
	w.clock.Advance(5 * time.Second)
	ok, _ := tb.Allow("cust-t")
	polls = append(polls, fmt.Sprintf("poll 5 at %s: allowed %v", w.at(), ok))
	return map[string]any{
		"restaurant":                          r.Name,
		"prep_learning":                       learn,
		"promise":                             promise,
		"calibration_declared":                cd.Stats(),
		"calibration_learned":                 cl.Stats(),
		"bias_correction_every_40_deliveries": bias,
		"long_poll":                           map[string]any{"version_before": ver, "woke_on_change": woke, "version_after": tv.Version, "state": tv.State},
		"rate_limit_0_2_per_s_burst_2":        polls,
	}
}

// ---------------------------------------------------------------------------
// 7. Failure drills.

// FailureDrills runs the failure table's drills on the real code.
func FailureDrills() map[string]any {
	return map[string]any{
		"payment_gateway_slow":        drillGatewaySlow(),
		"restaurant_tablet_offline":   drillTabletOffline(),
		"rider_offline_before_pickup": drillRiderOffline(false),
		"rider_offline_after_pickup":  drillRiderOffline(true),
		"region_outage":               drillRegionOutage(),
		"outbox_relay_crash":          drillRelayCrash(),
	}
}

func drillGatewaySlow() map[string]any {
	w := newWorld(fd.DefaultEngineConfig())
	slow := true
	w.gw.Latency = func(key string, attempt int) time.Duration {
		if slow {
			return 5 * time.Second // past the client's 2 s timeout (the gateway still charges)
		}
		return 300 * time.Millisecond
	}
	var ids []string
	for i := 0; i < 8; i++ {
		o, _, _ := w.e.PlaceOrder(fd.PlaceRequest{CustomerID: fmt.Sprintf("c%d", i), RestaurantID: "blr-r2",
			Lines: []fd.Line{{ItemID: "i01", Qty: 1}}, Drop: Home, IdempotencyKey: "k"})
		ids = append(ids, o.ID)
	}
	w.step(10 * time.Second)
	st := w.e.Stats()
	afterFirst := map[string]any{"gateway_calls": st.PayCalls, "skipped_by_breaker": st.BreakerSkips, "breaker": w.e.Pay.BreakerState(w.clock.Now())}
	w.step(50 * time.Second)
	slow = false
	w.step(2 * time.Minute)
	pending, captured := 0, 0
	for _, id := range ids {
		o, _ := w.e.Get(id)
		if o.Payment == fd.PayCaptured {
			captured++
		} else {
			pending++
		}
	}
	gt := w.gw.Totals()
	st = w.e.Stats()
	return map[string]any{
		"what":             "gateway answers in 5 s for the first minute; the client times out at 2 s; 8 orders waiting to pay",
		"after_10_seconds": afterFirst,
		"after_recovery":   map[string]any{"captured": captured, "still_pending": pending, "breaker": w.e.Pay.BreakerState(w.clock.Now()), "breaker_opened": w.e.Pay.BreakerOpened(), "gateway_calls": st.PayCalls},
		"gateway":          gt,
	}
}

func drillTabletOffline() map[string]any {
	w := newWorld(fd.DefaultEngineConfig())
	o, _, _ := w.e.PlaceOrder(fd.PlaceRequest{CustomerID: "c1", RestaurantID: "blr-r3", Lines: []fd.Line{{ItemID: "i01", Qty: 1}}, Drop: Home, IdempotencyKey: "k"})
	w.step(10 * time.Second)
	g1, _ := w.e.Get(o.ID)
	w.step(2*time.Minute + 50*time.Second)
	g2, _ := w.e.Get(o.ID)
	w.step(20 * time.Second)
	g3, _ := w.e.Get(o.ID)
	w.step(10 * time.Second)
	g4, _ := w.e.Get(o.ID)
	late, err := w.e.Accept("blr-r3", o.ID, 15)
	return map[string]any{
		"what":        "the tablet never answers; the acceptance window is 3 minutes after payment (paid at t+0m10s)",
		"at_t+0m10s":  map[string]any{"state": g1.State, "payment": g1.Payment},
		"at_t+3m00s":  map[string]any{"state": g2.State, "payment": g2.Payment},
		"at_t+3m20s":  map[string]any{"state": g3.State, "payment": g3.Payment, "reason": g3.Reason},
		"at_t+3m30s":  map[string]any{"state": g4.State, "payment": g4.Payment},
		"late_accept": map[string]any{"error": errText(err), "state": late.State},
		"history":     history(g4),
		"gateway":     w.gw.Totals(),
	}
}

func drillRiderOffline(afterPickup bool) map[string]any {
	w := newWorld(fd.DefaultEngineConfig())
	r := DemoRestaurants()[1]
	w.rider("blr-d1", p6(fd.Offset(r.Loc, 0.4, 0)))
	w.rider("blr-d2", p6(fd.Offset(r.Loc, -1.8, 0.5)))
	o, _, _ := w.e.PlaceOrder(fd.PlaceRequest{CustomerID: "c1", RestaurantID: r.ID, Lines: []fd.Line{{ItemID: "i01", Qty: 1}}, Drop: Home, IdempotencyKey: "k"})
	w.step(10 * time.Second)
	_, _ = w.e.Accept(r.ID, o.ID, 10)
	w.step(30 * time.Second)
	g, _ := w.e.Get(o.ID)
	first := g.RiderID
	var timeline []string
	timeline = append(timeline, fmt.Sprintf("%s assigned to %s", w.at(), first))
	if afterPickup {
		w.step(9*time.Minute + 30*time.Second)
		_, _ = w.e.MarkReady(r.ID, o.ID)
		_, _ = w.e.Pickup(first, o.ID)
		timeline = append(timeline, fmt.Sprintf("%s picked up by %s, then the app goes silent", w.at(), first))
		w.step(9*time.Minute+50*time.Second, first)
		g, _ = w.e.Get(o.ID)
		timeline = append(timeline, fmt.Sprintf("%s silent 9m50s: state %s", w.at(), g.State))
		w.step(20*time.Second, first)
		g, _ = w.e.Get(o.ID)
		timeline = append(timeline, fmt.Sprintf("%s silent 10m10s: state %s, payment %s, reason %s", w.at(), g.State, g.Payment, g.Reason))
	} else {
		w.step(80*time.Second, first)
		g, _ = w.e.Get(o.ID)
		timeline = append(timeline, fmt.Sprintf("%s silent 80s: rider %s", w.at(), g.RiderID))
		w.step(20*time.Second, first)
		g, _ = w.e.Get(o.ID)
		timeline = append(timeline, fmt.Sprintf("%s silent 100s: rider %q, state %s (back in the dispatch pool)", w.at(), g.RiderID, g.State))
		for g.RiderID == "" && w.clock.Now().Before(g.ExpectReady) {
			w.step(10*time.Second, first)
			g, _ = w.e.Get(o.ID)
		}
		timeline = append(timeline, fmt.Sprintf("%s reassigned to %s, food ready at t+%s", w.at(), g.RiderID, fmtDur(g.ExpectReady.Sub(fd.Epoch))))
	}
	return map[string]any{"timeline": timeline, "events": events(w.e, o.ID), "gateway": w.gw.Totals()}
}

func drillRegionOutage() map[string]any {
	clock := fd.NewManualClock(fd.Epoch)
	p := fd.NewPlatform(fd.PlatformConfig{Engine: fd.DefaultEngineConfig(), Cache: fd.DefaultCacheConfig(), Clock: clock})
	for _, c := range fd.DefaultCities() {
		c.Restaurants, c.Riders = 40, 30
		p.LaunchCity(c)
	}
	e, _ := p.Engine("blr")
	r := p.SortedRestaurants("blr")
	var rest fd.Restaurant
	for _, x := range r {
		if x.OpenAt(fd.Epoch) {
			rest = x
			break
		}
	}
	o, _, _ := e.PlaceOrder(fd.PlaceRequest{CustomerID: "c1", RestaurantID: rest.ID, Lines: []fd.Line{{ItemID: rest.Menu[0].ID, Qty: 1}},
		Drop: p6(fd.Offset(rest.Loc, 1, 0)), IdempotencyKey: "k"})
	clock.Advance(10 * time.Second)
	p.Tick()
	ridersBefore := e.Riders.Count()
	p.SetRegion("south", false)
	_, errDown := p.Engine("blr")
	_, errBom := p.Engine("bom")
	moved := p.Failover("south")
	e2, errAfter := p.Engine("blr")
	g, _ := e2.Get(o.ID)
	ridersAfter := e2.Riders.Count()
	return map[string]any{
		"what":                "the south region (home of Bengaluru) goes down",
		"partitions_before":   "blr home south, standby west",
		"blr_while_down":      errText(errDown),
		"bom_while_down":      errText(errBom),
		"failed_over":         moved,
		"blr_after_failover":  errText(errAfter),
		"partitions_after":    p.Partitions(),
		"paid_order_survives": map[string]any{"id": g.ID, "state": g.State, "payment": g.Payment},
		"rider_positions":     map[string]int{"before": ridersBefore, "after_failover": ridersAfter},
		"note":                "the switch is modelled: the order survives because both regions are the same process here; a real standby needs synchronous replication (RPO 0). Rider positions are dropped, as in a design that does not replicate them: riders reappear on their next ping",
	}
}

func drillRelayCrash() map[string]any {
	ob := fd.NewOutbox("blr")
	for i := 1; i <= 4; i++ {
		ob.Append(fmt.Sprintf("blr-o%06d", i), "order.placed", fd.Epoch, nil)
	}
	n := fd.NewNotifier()
	relay := &fd.Relay{Consumers: []fd.Consumer{n}, Batch: 10, CrashAfterSend: true}
	sent1 := relay.Run(ob)
	backlog := ob.Backlog()
	sent2 := relay.Run(ob)
	return map[string]any{
		"what":                        "the relay publishes 4 events and crashes before marking them published",
		"published_first_run":         sent1,
		"backlog_after_crash":         backlog,
		"published_second_run":        sent2,
		"backlog_after":               ob.Backlog(),
		"duplicates_dropped_by_inbox": n.Inbox.Duplicates,
		"notifications_sent":          n.Total,
	}
}
