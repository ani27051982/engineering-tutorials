//go:build regression

// Package regression holds the golden-file tests (the worked examples, the
// failure drills and the load-test simulations) and the named bug
// regressions of the food-delivery lesson. Each regression is named after
// the bug it keeps fixed. Run with
//
//	go test -tags regression ./tests/regression/
//
// Author: Animesh Kumar Dubey
package regression

import (
	"encoding/json"
	"fmt"
	"math"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"sync"
	"testing"
	"time"

	fd "tutorials/system-design/full-systems/food-delivery"
	"tutorials/system-design/full-systems/food-delivery/internal/scenarios"
	"tutorials/system-design/full-systems/food-delivery/internal/sim"
)

// TestGoldenFiles re-runs every scenario and simulation and compares with
// the committed JSON. A failure means behaviour changed; if that was
// intended, run `make golden` and review the diff.
func TestGoldenFiles(t *testing.T) {
	for name, value := range scenarios.All() {
		t.Run(name, func(t *testing.T) {
			raw, err := os.ReadFile(filepath.Join("golden", name+".json"))
			if err != nil {
				t.Fatalf("missing golden file (run `make golden`): %v", err)
			}
			var want, got any
			if err := json.Unmarshal(raw, &want); err != nil {
				t.Fatal(err)
			}
			data, _ := json.Marshal(value)
			_ = json.Unmarshal(data, &got)
			if !reflect.DeepEqual(want, got) {
				t.Fatalf("golden mismatch\nwant %s\ngot  %s", raw, data)
			}
		})
	}
}

type city struct {
	clock *fd.ManualClock
	gw    *fd.FakeGateway
	e     *fd.Engine
	r     fd.Restaurant
}

func newCity(gw fd.Gateway) *city {
	c := &city{clock: fd.NewManualClock(fd.Epoch), r: scenarios.DemoRestaurants()[0]}
	if gw == nil {
		c.gw = fd.NewFakeGateway()
		gw = c.gw
	}
	cat := fd.NewCatalogue(8)
	cat.Add(c.r)
	c.e = fd.NewEngine("Bengaluru", "blr", fd.DefaultEngineConfig(), fd.EngineDeps{Catalogue: cat, Gateway: gw, Clock: c.clock})
	return c
}

func (c *city) tick(d time.Duration) {
	for t := time.Duration(0); t < d; t += 10 * time.Second {
		c.clock.Advance(10 * time.Second)
		c.e.Tick()
	}
}

func (c *city) order(cust, key, coupon string, lines ...fd.Line) (fd.Order, error) {
	o, _, err := c.e.PlaceOrder(fd.PlaceRequest{CustomerID: cust, RestaurantID: c.r.ID, Lines: lines, Drop: scenarios.Home, Coupon: coupon, IdempotencyKey: key})
	return o, err
}

// Bug: the coupon store read the usage counter, decided, then wrote
// counter+1. 200 checkouts racing for a 50-use coupon all passed the check
// and the counter ended far below the real number of redemptions.
func TestRegression_CouponCheckThenActOverusesLimit(t *testing.T) {
	c := newCity(nil)
	c.e.Coupons.Add(fd.Coupon{Code: "FLASH", PercentOff: 50, MaxDiscount: 10000, TotalLimit: 50})
	var wg sync.WaitGroup
	for i := 0; i < 200; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			_, _ = c.order(fmt.Sprintf("c%d", i), "k", "FLASH", fd.Line{ItemID: "i01", Qty: 1})
		}(i)
	}
	wg.Wait()
	withCoupon := 0
	for _, o := range c.e.Orders() {
		if o.Quote.Coupon == "FLASH" {
			withCoupon++
		}
	}
	if withCoupon != 50 || c.e.Coupons.Used("FLASH") != 50 || c.e.Coupons.ActiveRedemptions("FLASH") != 50 {
		t.Fatalf("orders with the coupon %d, used %d", withCoupon, c.e.Coupons.Used("FLASH"))
	}
}

// Bug: the last portion of a limited dish was checked and then decremented
// in two steps, so two customers both got it.
func TestRegression_LastPortionSoldTwice(t *testing.T) {
	c := newCity(nil)
	c.e.SetupLimited(c.r.ID, "i04", 1)
	var wg sync.WaitGroup
	var mu sync.Mutex
	won := 0
	for i := 0; i < 64; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			if _, err := c.order(fmt.Sprintf("c%d", i), "k", "", fd.Line{ItemID: "i04", Qty: 1}); err == nil {
				mu.Lock()
				won++
				mu.Unlock()
			}
		}(i)
	}
	wg.Wait()
	initial, left, held := c.e.Inv.Totals()
	if won != 1 || left != 0 || initial != left+held {
		t.Fatalf("won %d, totals %d %d %d", won, initial, left, held)
	}
}

// Bug: every payment retry used a fresh idempotency key, so a charge that
// succeeded at the gateway but timed out on the way back was charged again.
func TestRegression_PaymentRetryWithNewKeyChargesTwice(t *testing.T) {
	c := newCity(nil)
	c.gw.Plan = func(key string, attempt int) fd.GatewayOutcome {
		var n int
		fmt.Sscanf(key, "blr-o%d:charge", &n)
		if n%3 == 0 && attempt == 1 { // every third order: charged, answer lost
			return fd.OutcomeTimeoutAfterCharge
		}
		return fd.OutcomeOK
	}
	var ids []string
	for i := 0; i < 20; i++ {
		o, err := c.order(fmt.Sprintf("c%d", i), "k", "", fd.Line{ItemID: "i01", Qty: 1})
		if err != nil {
			t.Fatal(err)
		}
		ids = append(ids, o.ID)
	}
	c.tick(time.Minute)
	for _, id := range ids {
		o, _ := c.e.Get(id)
		if o.Payment != fd.PayCaptured || len(c.gw.ChargesFor(id)) != 1 {
			t.Fatalf("%s: payment %s, charges %d", id, o.Payment, len(c.gw.ChargesFor(id)))
		}
	}
	if c.gw.Totals().DoubleCharged != 0 {
		t.Fatal("double charge")
	}
}

// slowGateway holds a charge in flight until released.
type slowGateway struct {
	*fd.FakeGateway
	entered chan struct{}
	release chan struct{}
	once    sync.Once
}

func (g *slowGateway) Charge(orderID, key string, amount fd.Money) (string, time.Duration, error) {
	g.once.Do(func() {
		close(g.entered)
		<-g.release
	})
	return g.FakeGateway.Charge(orderID, key, amount)
}

// Bug: a cancel that arrived while the charge call was in flight saw
// payment "pending", decided nothing had been charged and closed the order;
// the charge then landed and the customer kept paying for a cancelled
// order.
func TestRegression_CancelDuringInFlightChargeLeftMoneyTaken(t *testing.T) {
	gw := &slowGateway{FakeGateway: fd.NewFakeGateway(), entered: make(chan struct{}), release: make(chan struct{})}
	c := newCity(gw)
	o, _ := c.order("c1", "k", "", fd.Line{ItemID: "i01", Qty: 1})
	c.clock.Advance(10 * time.Second)
	done := make(chan struct{})
	go func() { c.e.Tick(); close(done) }()
	<-gw.entered
	cancelled, err := c.e.Cancel("c1", o.ID)
	if err != nil || cancelled.Payment != fd.PayRefundPending {
		t.Fatalf("a cancel during an in-flight charge must refund by key: %v %s", err, cancelled.Payment)
	}
	close(gw.release)
	<-done
	c.tick(30 * time.Second)
	g, _ := c.e.Get(o.ID)
	tot := gw.Totals()
	if g.State != fd.Refunded || tot.Captured != tot.Refunded || tot.Charges != 1 {
		t.Fatalf("state %s, gateway %+v", g.State, tot)
	}
}

// Bug: the ETA correction integrated the error of the corrected promise.
// Outcomes arrive ~35 minutes after the promise, so the integrator kept
// pushing after the error was gone and the bias swung between too early
// and too late. The fix estimates the raw model's error (an EWMA of
// actual - raw), which settles without overshooting.
func TestRegression_ETABiasIntegratorOscillates(t *testing.T) {
	m := fd.NewETAModel(true)
	const truth = 6.0 // riders are 6 minutes slower than the formula
	const delay = 60  // outcomes land 60 promises later
	var pending []float64
	prev, overshoot := 0.0, false
	for i := 0; i < 1500; i++ {
		raw := 30.0
		pending = append(pending, raw)
		if len(pending) > delay {
			m.ObserveDelivery(pending[0], pending[0]+truth)
			pending = pending[1:]
		}
		b := m.Bias()
		if b > truth+1e-9 || b < prev-1e-9 {
			overshoot = true
		}
		prev = b
	}
	if overshoot || math.Abs(m.Bias()-truth) > 0.01 {
		t.Fatalf("bias %v (overshoot %v)", m.Bias(), overshoot)
	}
}

// Bug: rider pings were applied in arrival order, so a ping delayed in the
// network moved a rider back to where they were a minute ago.
func TestRegression_LatePingMovesRiderBack(t *testing.T) {
	c := newCity(nil)
	c.e.RegisterRider("blr-d1", scenarios.Home)
	ahead := fd.Offset(scenarios.Home, 1, 0)
	if ok, _ := c.e.Location("blr-d1", ahead, 10); !ok {
		t.Fatal("new ping")
	}
	if ok, _ := c.e.Location("blr-d1", scenarios.Home, 9); ok {
		t.Fatal("a late ping must be dropped")
	}
	if p, _ := c.e.Riders.Get("blr-d1"); p.Loc != ahead {
		t.Fatal("position moved back")
	}
}

// Bug: after a regional failover the standby started with no rider
// positions, every busy rider looked silent since forever, and all their
// orders were reassigned or written off as lost at the first tick.
func TestRegression_FailoverWroteOffEveryBusyRider(t *testing.T) {
	c := newCity(nil)
	c.e.RegisterRider("blr-d1", fd.Offset(c.r.Loc, 2.5, 0))
	o, _ := c.order("c1", "k", "", fd.Line{ItemID: "i01", Qty: 1})
	c.tick(10 * time.Second)
	_, _ = c.e.Accept(c.r.ID, o.ID, 0)
	for i := int64(1); i <= 30; i++ { // the rider keeps pinging until assigned
		_, _ = c.e.Location("blr-d1", fd.Offset(c.r.Loc, 2.5, 0), i)
		c.tick(10 * time.Second)
	}
	if g, _ := c.e.Get(o.ID); g.RiderID != "blr-d1" {
		t.Fatalf("assigned: %q", g.RiderID)
	}
	c.e.ResetRiderIndex() // what Platform.Failover does
	c.tick(10 * time.Second)
	if g, _ := c.e.Get(o.ID); g.RiderID != "blr-d1" || c.e.Stats().RiderReassigned != 0 {
		t.Fatal("riders get the silence threshold again after a failover")
	}
	_, _ = c.e.Location("blr-d1", fd.Offset(c.r.Loc, 2.4, 0), 31) // reappears on the next ping
	if _, ok := c.e.Riders.Get("blr-d1"); !ok {
		t.Fatal("position rebuilt from the ping")
	}
}

// Bug: a city launch re-hashed cities onto partitions with hash(city) mod
// N, so adding one partition moved almost every existing city.
func TestRegression_HashModNMovedCitiesOnLaunch(t *testing.T) {
	l := sim.RunLaunch()
	if l.TableMovedCities != 0 || !l.ExistingUntouched || l.ModNMovedCities < l.CitiesBefore/2 {
		t.Fatalf("%+v", l)
	}
}

// Bug: the menu stayed cached for its TTL after a limited dish sold out, so
// customers kept adding it and got "sold out" at checkout. The sold-out
// event in the outbox now invalidates the cached menu.
func TestRegression_CachedMenuKeptOfferingSoldOutDish(t *testing.T) {
	clock := fd.NewManualClock(fd.Epoch)
	p := fd.NewPlatform(fd.PlatformConfig{Engine: fd.DefaultEngineConfig(), Cache: fd.DefaultCacheConfig(), Clock: clock, Metrics: fd.NewMetrics()})
	for _, c := range fd.DefaultCities() {
		c.Restaurants, c.Riders = 30, 5
		p.LaunchCity(c)
	}
	svc := fd.NewService(fd.ServiceConfig{Platform: p, Clock: clock})
	srv := httptest.NewServer(svc.Handler())
	defer srv.Close()
	var r fd.Restaurant
	for _, x := range p.SortedRestaurants("blr") {
		if x.OpenAt(fd.Epoch) && x.Menu[len(x.Menu)-1].Stock > 0 {
			r = x
			break
		}
	}
	e, _ := p.Engine("blr")
	dish := r.Menu[len(r.Menu)-1]
	e.SetupLimited(r.ID, dish.ID, 1)
	menu := func() (string, string) {
		resp, err := http.Get(srv.URL + "/v1/restaurants/" + r.ID + "/menu")
		if err != nil {
			t.Fatal(err)
		}
		defer resp.Body.Close()
		var body struct {
			Items []struct {
				ID        string `json:"id"`
				Available bool   `json:"available"`
			} `json:"items"`
		}
		_ = json.NewDecoder(resp.Body).Decode(&body)
		for _, it := range body.Items {
			if it.ID == dish.ID {
				return resp.Header.Get("X-Cache"), fmt.Sprint(it.Available)
			}
		}
		return resp.Header.Get("X-Cache"), "missing"
	}
	if _, avail := menu(); avail != "true" {
		t.Fatal("available at first")
	}
	if _, _, err := e.PlaceOrder(fd.PlaceRequest{CustomerID: "c", RestaurantID: r.ID, Lines: []fd.Line{{ItemID: dish.ID, Qty: 1}},
		Drop: fd.Offset(r.Loc, 1, 0), IdempotencyKey: "k"}); err != nil {
		t.Fatal(err)
	}
	clock.Advance(time.Second)
	p.Tick() // the relay publishes item.sold_out
	cache, avail := menu()
	if cache != "miss" || avail != "false" {
		t.Fatalf("after selling out: cache %s, available %s", cache, avail)
	}
}

// Bug: a tablet that came back online after the acceptance window could
// still accept an order that the customer had been told was cancelled.
func TestRegression_LateAcceptAfterWindowCookedACancelledOrder(t *testing.T) {
	c := newCity(nil)
	o, _ := c.order("c1", "k", "", fd.Line{ItemID: "i01", Qty: 1})
	c.tick(10 * time.Second)
	c.clock.Advance(3*time.Minute + time.Second) // no tick ran in between
	_, err := c.e.Accept(c.r.ID, o.ID, 0)
	if err == nil || !strings.Contains(err.Error(), "acceptance window") {
		t.Fatalf("late accept: %v", err)
	}
	c.tick(10 * time.Second)
	if g, _ := c.e.Get(o.ID); g.State != fd.Refunded {
		t.Fatalf("state %s", g.State)
	}
}
