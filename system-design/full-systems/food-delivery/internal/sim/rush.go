// The dinner-rush simulation: one city on a virtual clock, driving the real
// order engine (saga, payments, timers, dispatch, ETA) with modelled
// customers, restaurants and riders. Same seed, same numbers, every run.
//
// Workload: Poisson arrivals ramping from 15 to 60 orders a minute over
// the first 20 minutes, holding until minute 60, falling to 15 by minute
// 90; then no new orders and the run continues until every order is
// finished. Restaurant popularity is skewed (weight 1/rank^0.6). Kitchens
// slow down with load (true prep = declared x (1 + 0.04 x orders in the
// kitchen, at most 15) x noise), 2% of restaurant tablets are offline, 2%
// of orders are rejected, the gateway declines 1% and times out on 3% of
// first attempts (two thirds of those after charging). A rider goes silent
// for 15 minutes in 0.25% of the assignments and in 0.25% of the pickups.
//
// Author: Animesh Kumar Dubey

package sim

import (
	"container/heap"
	"fmt"
	"math"
	"math/rand/v2"
	"sort"
	"time"

	fd "tutorials/system-design/full-systems/food-delivery"
)

// RushConfig is one configuration of the dinner rush.
type RushConfig struct {
	Name     string
	Dispatch fd.DispatchConfig
	LearnETA bool
	Riders   int
	Seed     uint64
	StopAt   time.Duration // optional: stop early (profiling); 0 = run to the end
}

// RushConfigs are the four configurations of make load-test.
func RushConfigs() []RushConfig {
	greedy := fd.GreedyDispatch()
	batched := fd.DefaultDispatch()
	batched.Stacking = false
	stacked := fd.DefaultDispatch()
	return []RushConfig{
		{Name: "greedy, declared prep times", Dispatch: greedy, LearnETA: false, Riders: 1500, Seed: 42},
		{Name: "batched 30 s, learned prep", Dispatch: batched, LearnETA: true, Riders: 1500, Seed: 42},
		{Name: "batched + stacking", Dispatch: stacked, LearnETA: true, Riders: 1500, Seed: 42},
		{Name: "batched + stacking, 1,100 riders", Dispatch: stacked, LearnETA: true, Riders: 1100, Seed: 42},
	}
}

// RushResult is what one run measured.
type RushResult struct {
	Name               string              `json:"name"`
	Dispatch           string              `json:"dispatch"`
	Riders             int                 `json:"riders"`
	Placed             int                 `json:"orders_placed"`
	Delivered          int                 `json:"delivered"`
	Refunded           int                 `json:"refunded"`
	CancelledNoCharge  int                 `json:"cancelled_without_charge"`
	Stuck              int                 `json:"stuck_in_non_terminal_state"`
	PeakOrdersPerMin   int                 `json:"peak_orders_per_minute"`
	AssignP50s         float64             `json:"assignment_latency_p50_s"`
	AssignP95s         float64             `json:"assignment_latency_p95_s"`
	AssignP99s         float64             `json:"assignment_latency_p99_s"`
	SinceAcceptP50s    float64             `json:"acceptance_to_assignment_p50_s"` // the same clock for every setup
	SinceAcceptP99s    float64             `json:"acceptance_to_assignment_p99_s"`
	DeliveryP50m       float64             `json:"delivery_p50_min"`
	DeliveryP95m       float64             `json:"delivery_p95_min"`
	DeliveryP99m       float64             `json:"delivery_p99_min"`
	RiderIdleAtRestMin float64             `json:"rider_wait_at_restaurant_avg_min"`
	FoodWaitMin        float64             `json:"food_waiting_for_rider_avg_min"`
	StackedPct         float64             `json:"orders_stacked_pct"`
	UtilisationPct     float64             `json:"rider_utilisation_peak_pct"` // mean share of riders busy over the 19:20 to 20:00 peak
	ETA                fd.CalibrationStats `json:"eta"`
	AutoRejected       int                 `json:"auto_rejected_tablet_offline"`
	Rejected           int                 `json:"rejected_by_restaurant"`
	Declined           int                 `json:"payment_declined"`
	PayRetries         int                 `json:"payment_retries"`
	Reassigned         int                 `json:"rider_reassigned"`
	RiderLost          int                 `json:"refunded_rider_lost"`
	SoldOut            int                 `json:"sold_out_rejections"`
	CouponRejected     int                 `json:"coupon_rejections"`
	DoubleCharged      int                 `json:"orders_charged_twice"`
	CouponOveruse      int                 `json:"coupon_redemptions_over_limit"`
	Oversold           int                 `json:"portions_oversold"`
	MoneyBalanced      bool                `json:"money_balanced"`
	Timeline           []RushMinute        `json:"timeline"`
}

// RushMinute is one 5-minute bucket of the timeline.
type RushMinute struct {
	Minute    int     `json:"minute"`
	Placed    int     `json:"placed"`
	InKitchen int     `json:"orders_in_kitchen"` // accepted, not yet picked up
	BusyPct   float64 `json:"riders_busy_pct"`
}

type ev struct {
	at   time.Time
	seq  int
	kind string
	id   string
}

type evq []ev

func (q evq) Len() int { return len(q) }
func (q evq) Less(i, j int) bool {
	if !q[i].at.Equal(q[j].at) {
		return q[i].at.Before(q[j].at)
	}
	return q[i].seq < q[j].seq
}
func (q evq) Swap(i, j int) { q[i], q[j] = q[j], q[i] }
func (q *evq) Push(x any)   { *q = append(*q, x.(ev)) }
func (q *evq) Pop() any {
	old := *q
	x := old[len(old)-1]
	*q = old[:len(old)-1]
	return x
}

type simRider struct {
	id        string
	loc       fd.Point
	home      fd.Point
	kmPerMin  float64 // straight-line speed
	seq       int64
	silentTil time.Time
	busy      bool
	waitFrom  time.Time // arrived at a restaurant, waiting for food
	handoff   time.Time // at a drop, handing over until then
	lastPing  time.Time
}

// Hash01 maps a string to [0, 1) deterministically.
func Hash01(s string) float64 {
	var h uint64 = 1469598103934665603
	for i := 0; i < len(s); i++ {
		h ^= uint64(s[i])
		h *= 1099511628211
	}
	h ^= h >> 29
	h *= 0xbf58476d1ce4e5b9
	h ^= h >> 32
	return float64(h%1_000_000) / 1_000_000
}

// RushGatewayPlan: 1% declines, 2% time out after charging, 1% before.
func RushGatewayPlan(key string, attempt int) fd.GatewayOutcome {
	if attempt > 1 {
		return fd.OutcomeOK
	}
	switch h := Hash01(key); {
	case h < 0.01:
		return fd.OutcomeDecline
	case h < 0.03:
		return fd.OutcomeTimeoutAfterCharge
	case h < 0.04:
		return fd.OutcomeTimeoutBeforeCharge
	}
	return fd.OutcomeOK
}

func arrivalRate(min float64) float64 {
	switch {
	case min < 20:
		return 15 + (60-15)*min/20
	case min < 60:
		return 60
	case min < 90:
		return 60 - (60-15)*(min-60)/30
	}
	return 0
}

// RunRush runs one configuration.
func RunRush(c RushConfig) RushResult {
	_, r := debugRush(c)
	return r
}

func debugRush(c RushConfig) (*fd.Engine, RushResult) {
	clock := fd.NewManualClock(fd.Epoch)
	cat := fd.NewCatalogue(8)
	gw := fd.NewFakeGateway()
	gw.Plan = RushGatewayPlan
	cfg := fd.DefaultEngineConfig()
	cfg.Dispatch, cfg.LearnETA, cfg.Seed = c.Dispatch, c.LearnETA, c.Seed
	e := fd.NewEngine("Bengaluru", "blr", cfg, fd.EngineDeps{Catalogue: cat, Gateway: gw, Clock: clock})
	spec := fd.CitySpec{Name: "Bengaluru", Code: "blr", Center: fd.Point{Lat: 12.9716, Lng: 77.5946}, Restaurants: 400, Riders: c.Riders, Seed: 11}
	fd.SeedCity(cat, e, spec)
	// Arrivals have their own random stream and every behaviour of a
	// restaurant or rider is a hash of the order or rider id, so every
	// configuration sees the same customers and the same kitchens.
	rng := rand.New(rand.NewPCG(c.Seed, 3))
	riderRng := rand.New(rand.NewPCG(c.Seed, 5))

	// restaurants open at dinner, by popularity
	var rests []fd.Restaurant
	for _, id := range cat.IDs("Bengaluru") {
		r, _ := cat.Get(id)
		if r.OpenAt(fd.Epoch) {
			rests = append(rests, r)
		}
	}
	rng.Shuffle(len(rests), func(i, j int) { rests[i], rests[j] = rests[j], rests[i] })
	weights := make([]float64, len(rests))
	total := 0.0
	for i := range rests {
		weights[i] = 1 / math.Pow(float64(i+1), 0.6)
		total += weights[i]
	}
	pick := func() fd.Restaurant {
		x := rng.Float64() * total
		for i, w := range weights {
			if x < w {
				return rests[i]
			}
			x -= w
		}
		return rests[len(rests)-1]
	}
	offline := map[string]bool{}
	for _, r := range rests {
		if Hash01("tablet|"+r.ID) < 0.02 {
			offline[r.ID] = true
		}
	}
	byID := map[string]fd.Restaurant{}
	for _, r := range rests {
		byID[r.ID] = r
	}

	riders := map[string]*simRider{}
	var riderIDs []string
	for i := 1; i <= c.Riders; i++ {
		id := fmt.Sprintf("blr-d%04d", i)
		p, _ := e.Riders.Get(id)
		riders[id] = &simRider{id: id, loc: p.Loc, home: p.Loc, kmPerMin: (16 + 6*riderRng.Float64()) / fd.RoadFactor / 60}
		riderIDs = append(riderIDs, id)
	}

	q := &evq{}
	seq := 0
	push := func(at time.Time, kind, id string) {
		seq++
		heap.Push(q, ev{at: at, seq: seq, kind: kind, id: id})
	}
	kitchen := map[string]int{} // restaurant -> orders being prepared

	// outbox consumer: restaurant tablets react to paid orders, riders to assignments
	relay := &fd.Relay{Batch: 512}
	cons := &rushConsumer{on: func(evt fd.Event) {
		switch evt.Type {
		case "order.paid":
			o, _ := e.Get(evt.OrderID)
			if offline[o.RestaurantID] {
				return
			}
			push(clock.Now().Add(time.Duration(15+75*Hash01("acceptdelay|"+evt.OrderID))*time.Second), "accept", evt.OrderID)
		case "order.rider_assigned":
			r := riders[evt.Data["rider_id"]]
			r.busy = true
			if Hash01("silent|"+evt.OrderID+r.id) < 0.0025 {
				r.silentTil = clock.Now().Add(15 * time.Minute)
			}
		}
	}}
	relay.Consumers = []fd.Consumer{cons}

	step := 10 * time.Second
	end := fd.Epoch.Add(180 * time.Minute)
	if c.StopAt > 0 {
		end = fd.Epoch.Add(c.StopAt)
	}
	nextArrival := fd.Epoch
	customers := 0
	var idleWaits []float64
	var utilSum float64
	var utilN int
	var timeline []RushMinute
	bucketPlaced := 0

	advanceArrival := func(now time.Time) time.Time {
		min := now.Sub(fd.Epoch).Minutes()
		rate := arrivalRate(min)
		if rate <= 0 {
			return end.Add(time.Hour)
		}
		gap := -math.Log(1-rng.Float64()) / (rate / 60) // seconds
		return now.Add(time.Duration(gap * float64(time.Second)))
	}
	nextArrival = advanceArrival(fd.Epoch)

	for now := fd.Epoch; now.Before(end); now = now.Add(step) {
		clock.Set(now)
		// 1. new orders
		for nextArrival.Before(now.Add(step)) && nextArrival.Before(fd.Epoch.Add(90*time.Minute)) {
			r := pick()
			customers++
			cust := fmt.Sprintf("c%05d", rng.IntN(6000))
			ang, dist := rng.Float64()*2*math.Pi, r.RadiusKm*0.7*math.Sqrt(rng.Float64())
			drop := fd.Offset(r.Loc, dist*math.Cos(ang), dist*math.Sin(ang))
			var lines []fd.Line
			n := 1 + rng.IntN(3)
			for k := 0; k < n; k++ {
				it := r.Menu[rng.IntN(len(r.Menu))]
				lines = append(lines, fd.Line{ItemID: it.ID, Qty: 1 + rng.IntN(2)})
			}
			if last := r.Menu[len(r.Menu)-1]; last.Stock > 0 && rng.Float64() < 0.3 {
				lines = append(lines, fd.Line{ItemID: last.ID, Qty: 1})
			}
			req := fd.PlaceRequest{CustomerID: cust, RestaurantID: r.ID, Lines: mergeLines(lines), Drop: drop,
				IdempotencyKey: fmt.Sprintf("k%06d", customers)}
			if rng.Float64() < 0.12 {
				req.Coupon = "WELCOME50"
			}
			_, _, err := e.PlaceOrder(req)
			if err != nil && req.Coupon != "" {
				req.Coupon, req.IdempotencyKey = "", req.IdempotencyKey+"b"
				_, _, err = e.PlaceOrder(req)
			}
			if err == nil {
				bucketPlaced++
			}
			nextArrival = advanceArrival(nextArrival)
		}
		// 2. restaurant events due
		for q.Len() > 0 && !(*q)[0].at.After(now) {
			x := heap.Pop(q).(ev)
			o, _ := e.Get(x.id)
			r := byID[o.RestaurantID]
			switch x.kind {
			case "accept":
				if Hash01("reject|"+x.id) < 0.02 {
					_, _ = e.Reject(r.ID, x.id, "item unavailable")
					continue
				}
				if _, err := e.Accept(r.ID, x.id, r.PrepMin); err != nil {
					continue
				}
				load := kitchen[r.ID]
				kitchen[r.ID]++
				prep := r.PrepMin * (1 + 0.04*math.Min(float64(load), 15)) * (0.85 + 0.4*Hash01("prep|"+x.id))
				push(now.Add(time.Duration(prep*float64(time.Minute))), "ready", x.id)
			case "ready":
				kitchen[r.ID]--
				_, _ = e.MarkReady(r.ID, x.id)
			}
		}
		// 3. riders move, pick up, deliver, ping
		for _, id := range riderIDs {
			r := riders[id]
			if now.Before(r.silentTil) {
				continue
			}
			moved := moveRider(e, r, now, step, &idleWaits)
			if moved || now.Sub(r.lastPing) >= 30*time.Second {
				r.seq++
				_, _ = e.Location(id, r.loc, r.seq)
				r.lastPing = now
			}
		}
		// 4. timers, dispatch, outbox
		e.Tick()
		relay.Run(e.Outbox)
		// utilisation and timeline
		online, busy := e.RiderCounts()
		min := int(now.Sub(fd.Epoch).Minutes())
		if min >= 20 && min < 60 && online > 0 {
			utilSum += float64(busy) / float64(online)
			utilN++
		}
		if now.Sub(fd.Epoch)%(5*time.Minute) == 0 && min < 120 {
			waiting := 0
			for st, n := range e.InFlight() {
				if st == fd.Accepted || st == fd.Preparing || st == fd.Ready {
					waiting += n
				}
			}
			busyPct := 0.0
			if online > 0 {
				busyPct = round1(100 * float64(busy) / float64(online))
			}
			timeline = append(timeline, RushMinute{Minute: min, Placed: bucketPlaced, InKitchen: waiting, BusyPct: busyPct})
			bucketPlaced = 0
		}
		if now.After(fd.Epoch.Add(95*time.Minute)) && len(e.InFlight()) == 0 && q.Len() == 0 {
			break
		}
	}
	return e, summarise(c, e, gw, idleWaits, utilSum, utilN, timeline)
}

type rushConsumer struct{ on func(fd.Event) }

func (c *rushConsumer) Name() string      { return "simulation" }
func (c *rushConsumer) Handle(e fd.Event) { c.on(e) }

func mergeLines(in []fd.Line) []fd.Line {
	m := map[string]int{}
	var order []string
	for _, l := range in {
		if _, ok := m[l.ItemID]; !ok {
			order = append(order, l.ItemID)
		}
		m[l.ItemID] += l.Qty
	}
	out := make([]fd.Line, 0, len(order))
	for _, id := range order {
		out = append(out, fd.Line{ItemID: id, Qty: min(m[id], 3)})
	}
	return out
}

// moveRider advances one rider by one step and reports whether it moved.
func moveRider(e *fd.Engine, r *simRider, now time.Time, step time.Duration, idle *[]float64) bool {
	budget := r.kmPerMin * step.Minutes()
	if !r.busy {
		if fd.DistanceKm(r.loc, r.home) > 0.05 {
			r.loc, _ = fd.MoveTowards(r.loc, r.home, budget)
			return true
		}
		return false
	}
	tasks, _ := e.Assignments(r.id)
	if len(tasks) == 0 {
		r.busy, r.waitFrom, r.handoff = false, time.Time{}, time.Time{}
		return false
	}
	// next stop: the first task not yet picked up, else the first drop
	for _, t := range tasks {
		if t.State == fd.PickedUp {
			continue
		}
		if fd.DistanceKm(r.loc, t.Pickup) > 0.02 {
			var arrived bool
			r.loc, arrived = fd.MoveTowards(r.loc, t.Pickup, budget)
			if arrived {
				r.waitFrom = now
			}
			return true
		}
		if r.waitFrom.IsZero() {
			r.waitFrom = now
		}
		if t.State == fd.Ready {
			if _, err := e.Pickup(r.id, t.OrderID); err == nil {
				*idle = append(*idle, now.Sub(r.waitFrom).Minutes())
				r.waitFrom = time.Time{}
				if Hash01("silent-after|"+t.OrderID) < 0.0025 {
					r.silentTil = now.Add(15 * time.Minute)
				}
			}
		}
		return false
	}
	t := tasks[0]
	if fd.DistanceKm(r.loc, t.Drop) > 0.02 {
		r.loc, _ = fd.MoveTowards(r.loc, t.Drop, budget)
		return true
	}
	if r.handoff.IsZero() {
		r.handoff = now.Add(time.Duration(fd.HandoffMin * float64(time.Minute)))
	}
	if !now.Before(r.handoff) {
		_, _ = e.Deliver(r.id, t.OrderID)
		r.handoff = time.Time{}
	}
	return false
}

func summarise(c RushConfig, e *fd.Engine, gw *fd.FakeGateway, idle []float64, utilSum float64, utilN int, tl []RushMinute) RushResult {
	st := e.Stats()
	res := RushResult{Name: c.Name, Dispatch: c.Dispatch.Strategy, Riders: c.Riders, Placed: st.Placed, Delivered: st.Delivered,
		Refunded: st.Refunded, CancelledNoCharge: st.CancelledFree, AutoRejected: st.AutoRejected,
		Rejected: st.RestaurantRejected, Declined: st.PaymentDeclined, PayRetries: st.PayRetries,
		Reassigned: st.RiderReassigned, RiderLost: st.RiderLost, SoldOut: st.SoldOut, CouponRejected: st.CouponRejected,
		Timeline: tl}
	for _, n := range e.InFlight() {
		res.Stuck += n
	}
	for _, n := range st.PlacedPerMinute {
		res.PeakOrdersPerMin = max(res.PeakOrdersPerMin, n)
	}
	res.AssignP50s = round1(fd.Percentile(st.AssignLatencySec, 50))
	res.AssignP95s = round1(fd.Percentile(st.AssignLatencySec, 95))
	res.AssignP99s = round1(fd.Percentile(st.AssignLatencySec, 99))
	res.SinceAcceptP50s = round1(fd.Percentile(st.AssignSinceAcceptSec, 50))
	res.SinceAcceptP99s = round1(fd.Percentile(st.AssignSinceAcceptSec, 99))
	res.DeliveryP50m = round1(fd.Percentile(st.DeliveryMin, 50))
	res.DeliveryP95m = round1(fd.Percentile(st.DeliveryMin, 95))
	res.DeliveryP99m = round1(fd.Percentile(st.DeliveryMin, 99))
	res.RiderIdleAtRestMin = round2(mean(idle))
	res.FoodWaitMin = round2(mean(st.FoodWaitMin))
	if st.Assignments > 0 {
		res.StackedPct = round1(100 * float64(2*st.StackedJobs) / float64(st.Assignments+st.StackedJobs))
	}
	if utilN > 0 {
		res.UtilisationPct = round1(100 * utilSum / float64(utilN))
	}
	res.ETA = e.Calib.Stats()
	g := gw.Totals()
	res.DoubleCharged = g.DoubleCharged
	res.CouponOveruse = couponOveruse(e, "WELCOME50")
	initial, left, held := e.Inv.Totals()
	if left < 0 || initial != left+held {
		res.Oversold = initial - left - held
	}
	// money: captured - refunded == sum of delivered orders' totals
	var delivered fd.Money
	for _, o := range e.Orders() {
		if o.State == fd.Delivered {
			delivered += o.Quote.Total
		}
	}
	res.MoneyBalanced = g.Captured-g.Refunded == delivered
	return res
}

// couponOveruse counts from the orders themselves, not from the counters of
// the coupon store that is being checked: how many live or delivered orders
// carry the coupon beyond its total or its per-customer limit.
func couponOveruse(e *fd.Engine, code string) int {
	c, _ := e.Coupons.Get(code)
	total, over, per := 0, 0, map[string]int{}
	for _, o := range e.Orders() {
		if o.Quote.Coupon != code || o.State == fd.Cancelled || o.State == fd.Refunded {
			continue
		}
		total++
		if per[o.CustomerID]++; c.PerCustomer > 0 && per[o.CustomerID] > c.PerCustomer {
			over++
		}
	}
	return max(over, total-c.TotalLimit, 0)
}

func mean(xs []float64) float64 {
	if len(xs) == 0 {
		return 0
	}
	s := 0.0
	for _, x := range xs {
		s += x
	}
	return s / float64(len(xs))
}

func round1(v float64) float64 { return math.Round(v*10) / 10 }
func round2(v float64) float64 { return math.Round(v*100) / 100 }

// SortedKeys returns the keys of a map, sorted.
func SortedKeys[V any](m map[string]V) []string {
	out := make([]string, 0, len(m))
	for k := range m {
		out = append(out, k)
	}
	sort.Strings(out)
	return out
}
