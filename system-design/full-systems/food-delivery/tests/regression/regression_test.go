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
	"context"
	"encoding/json"
	"errors"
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
	c.e.AfterOutage()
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

// Bug: near the poles a degree of longitude is almost no distance, so the box
// around the point covered billions of cells; one search with lat=90 took all
// the memory of the server.
func TestRegression_SearchAtThePoleAteAllMemory(t *testing.T) {
	for _, lat := range []float64{89.9, 90, -90} {
		if n := len(fd.CellsWithin(fd.Point{Lat: lat}, 8)); n > 10000 {
			t.Fatalf("latitude %v: %d cells", lat, n)
		}
	}
}

// Bug: while the breaker is open an order makes no attempts, so the limit of
// six attempts was never reached. Orders waited for hours and were charged
// when the gateway came back.
func TestRegression_GatewayDownForHoursChargedOldOrders(t *testing.T) {
	c := newCity(nil)
	down := true
	c.gw.Plan = func(string, int) fd.GatewayOutcome {
		if down {
			return fd.OutcomeError
		}
		return fd.OutcomeOK
	}
	for i := 0; i < 40; i++ {
		if _, err := c.order(fmt.Sprint("c", i), "k", "", fd.Line{ItemID: "i01", Qty: 1}); err != nil {
			t.Fatal(err)
		}
	}
	c.tick(11 * time.Minute)
	for _, o := range c.e.Orders() {
		if o.State != fd.Cancelled || o.Reason != "payment_unavailable" {
			t.Fatalf("%s after 11 minutes: %s, payment %s", o.ID, o.State, o.Payment)
		}
	}
	down = false
	c.tick(20 * time.Minute)
	for _, o := range c.e.Orders() {
		if !o.Terminal() {
			t.Fatalf("%s: %s, payment %s", o.ID, o.State, o.Payment)
		}
	}
	if g := c.gw.Totals(); g.Captured != 0 {
		t.Fatalf("charged for orders given up long ago: %+v", g)
	}
}

// Bug: a refund by key was answered "no charge", the order was closed, and
// then the slow charge landed: the customer paid for a cancelled order.
func TestRegression_ChargeLandedAfterTheRefund(t *testing.T) {
	gw := fd.NewFakeGateway()
	if _, none, _, err := gw.Refund("o1:refund", "o1:charge", 50000); err != nil || !none {
		t.Fatal("nothing to refund yet")
	}
	if id, _, err := gw.Charge("o1", "o1:charge", 50000); !errors.Is(err, fd.ErrDeclined) || gw.Totals().Captured != 0 {
		t.Fatalf("the late charge went through: %q %v", id, err)
	}
}

// Bug: every cancelled order gave its portions back, also when the food had
// been cooked and carried away by a lost rider, so the last thali was sold a
// second time although it no longer existed.
func TestRegression_LostFoodWentBackOnSale(t *testing.T) {
	c := newCity(nil)
	c.e.SetupLimited(c.r.ID, "i04", 1)
	c.e.RegisterRider("blr-d1", fd.Offset(c.r.Loc, 2, 0))
	o, err := c.order("c1", "k", "", fd.Line{ItemID: "i04", Qty: 1})
	if err != nil {
		t.Fatal(err)
	}
	c.tick(10 * time.Second)
	_, _ = c.e.Accept(c.r.ID, o.ID, 0)
	for i := int64(1); i <= 90; i++ {
		_, _ = c.e.Location("blr-d1", fd.Offset(c.r.Loc, 2, 0), i)
		c.tick(10 * time.Second)
	}
	_, _ = c.e.MarkReady(c.r.ID, o.ID)
	if _, err := c.e.Pickup("blr-d1", o.ID); err != nil {
		t.Fatal(err)
	}
	c.tick(11 * time.Minute) // silent
	if g, _ := c.e.Get(o.ID); g.State != fd.Refunded || g.Reason != "rider_lost" {
		t.Fatalf("%s %s", g.State, g.Reason)
	}
	if _, err := c.order("c2", "k", "", fd.Line{ItemID: "i04", Qty: 1}); !errors.Is(err, fd.ErrSoldOut) {
		t.Fatalf("the lost portion was sold again: %v", err)
	}
	if initial, left, held := c.e.Inv.Totals(); left != 0 || initial != left+held {
		t.Fatalf("portions %d, left %d, held %d", initial, left, held)
	}
}

// Bug: a menu load that had read the old stock finished after the sold-out
// event and put the old menu back into the cache for another 90 s.
func TestRegression_OldLoadUndidTheSoldOutInvalidation(t *testing.T) {
	c := fd.NewMenuCache(fd.DefaultCacheConfig())
	now := func() time.Time { return fd.Epoch }
	read, finish, served := make(chan struct{}), make(chan struct{}), make(chan struct{})
	go func() {
		defer close(served)
		_, _, _ = c.GetOrLoad(context.Background(), "r", now, func() ([]byte, error) {
			close(read)
			<-finish
			return []byte("1 left"), nil
		})
	}()
	<-read
	c.Invalidate("r") // the last portion was sold while the load was running
	close(finish)
	<-served
	v, out, _ := c.GetOrLoad(context.Background(), "r", now, func() ([]byte, error) { return []byte("sold out"), nil })
	if string(v) != "sold out" || out != fd.Miss {
		t.Fatalf("after the invalidation the cache serves %q (%s)", v, out)
	}
}

// Bug: when an order was rejected and its portion came back, the menu went on
// saying "sold out" until the cached copy ran out.
func TestRegression_PortionCameBackButTheMenuStayedSoldOut(t *testing.T) {
	c := newCity(nil)
	c.e.SetupLimited(c.r.ID, "i04", 1)
	cache := fd.NewMenuCache(fd.DefaultCacheConfig())
	relay := &fd.Relay{Batch: 10, Consumers: []fd.Consumer{&fd.CacheInvalidator{Cache: cache, Inbox: fd.NewInbox()}}}
	menu := func() (string, fd.CacheOutcome) {
		v, out, _ := cache.GetOrLoad(context.Background(), c.r.ID, c.clock.Now, func() ([]byte, error) {
			n, _ := c.e.Inv.Left(c.r.ID, "i04")
			return []byte(fmt.Sprint("left ", n)), nil
		})
		return string(v), out
	}
	o, _ := c.order("c1", "k", "", fd.Line{ItemID: "i04", Qty: 1})
	relay.Run(c.e.Outbox)
	if v, _ := menu(); v != "left 0" {
		t.Fatal(v)
	}
	if _, err := c.e.Reject(c.r.ID, o.ID, ""); err != nil {
		t.Fatal(err)
	}
	relay.Run(c.e.Outbox)
	if v, out := menu(); v != "left 1" {
		t.Fatalf("the portion is back, the menu says %q (%s)", v, out)
	}
}

// Bug: the key alone decided what a repeat was. A second, different order
// under a used key got the first order back, and customer "a|b" with key "c"
// shared an entry with customer "a" and key "b|c".
func TestRegression_ReusedKeySwallowedAnotherOrder(t *testing.T) {
	c := newCity(nil)
	first, err := c.order("a|b", "c", "", fd.Line{ItemID: "i01", Qty: 1})
	if err != nil {
		t.Fatal(err)
	}
	if o, err := c.order("a", "b|c", "", fd.Line{ItemID: "i02", Qty: 1}); err != nil || o.ID == first.ID || o.CustomerID != "a" {
		t.Fatalf("customer a got order %s of customer %q: %v", o.ID, o.CustomerID, err)
	}
	if o, err := c.order("a|b", "c", "", fd.Line{ItemID: "i02", Qty: 5}); err == nil {
		t.Fatalf("another cart under a used key was answered with %s, %+v", o.ID, o.Lines)
	}
	if again, err := c.order("a|b", "c", "", fd.Line{ItemID: "i01", Qty: 1}); err != nil || again.ID != first.ID {
		t.Fatalf("a true repeat still gets the first order: %v", err)
	}
}

// Bug: a dispatch round looked at the 150 longest-waiting orders only. When
// no rider could reach those, no other order in the city got a rider.
func TestRegression_UnreachableOrdersBlockedDispatch(t *testing.T) {
	c := newCity(nil)
	cfg := c.e.Config().Dispatch
	far := c.r
	far.ID, far.Loc = "blr-far", fd.Offset(c.r.Loc, 12, 0)
	cat := fd.NewCatalogue(8)
	cat.Add(c.r)
	cat.Add(far)
	c.e = fd.NewEngine("Bengaluru", "blr", fd.DefaultEngineConfig(), fd.EngineDeps{Catalogue: cat, Gateway: c.gw, Clock: c.clock})
	c.e.RegisterRider("blr-d1", c.r.Loc)
	place := func(r fd.Restaurant, cust string) string {
		o, _, err := c.e.PlaceOrder(fd.PlaceRequest{CustomerID: cust, RestaurantID: r.ID, Lines: []fd.Line{{ItemID: "i01", Qty: 1}}, Drop: r.Loc, IdempotencyKey: "k"})
		if err != nil {
			t.Fatal(err)
		}
		return o.ID
	}
	for i := 0; i < cfg.MaxJobs; i++ {
		place(far, fmt.Sprint("c", i))
	}
	c.tick(10 * time.Second)
	for _, o := range c.e.PendingForRestaurant(far.ID) {
		_, _ = c.e.Accept(far.ID, o.ID, 0)
	}
	seq := int64(0)
	run := func(d time.Duration) {
		for x := time.Duration(0); x < d; x += 10 * time.Second {
			seq++
			_, _ = c.e.Location("blr-d1", c.r.Loc, seq)
			c.tick(10 * time.Second)
		}
	}
	run(5 * time.Minute)
	near := place(c.r, "near")
	run(10 * time.Second)
	_, _ = c.e.Accept(c.r.ID, near, 0)
	run(15 * time.Minute)
	if o, _ := c.e.Get(near); o.RiderID != "blr-d1" {
		t.Fatalf("a free rider stands at the restaurant, the order has rider %q", o.RiderID)
	}
}

// Bug: a rider app that restarted and counted from 1 again was ignored until
// it passed its old number, and the order was written off as lost although a
// ping came every 10 s.
func TestRegression_RestartedRiderAppWasIgnored(t *testing.T) {
	c := newCity(nil)
	c.e.RegisterRider("blr-d1", scenarios.Home)
	_, _ = c.e.Location("blr-d1", scenarios.Home, 5000)
	at := fd.Offset(scenarios.Home, 1, 0)
	accepted := time.Duration(0)
	for i := int64(1); i <= 9 && accepted == 0; i++ {
		c.clock.Advance(10 * time.Second)
		if ok, _ := c.e.Location("blr-d1", at, i); ok {
			accepted = time.Duration(i) * 10 * time.Second
		}
	}
	if accepted == 0 || accepted >= c.e.Config().RiderSilentBeforePickup {
		t.Fatalf("pings of the restarted app accepted after %v", accepted)
	}
	if ok, _ := c.e.Location("blr-d1", at, 5); ok {
		t.Fatal("inside the new count a late ping is still dropped")
	}
}

// Bug: tablets cannot accept while their region is down, but the acceptance
// window went on. The first tick after an outage of more than three minutes
// rejected and refunded every paid order.
func TestRegression_OutageRejectedEveryPaidOrder(t *testing.T) {
	for _, failover := range []bool{true, false} {
		clock := fd.NewManualClock(fd.Epoch)
		p := fd.NewPlatform(fd.PlatformConfig{Engine: fd.DefaultEngineConfig(), Cache: fd.DefaultCacheConfig(), Clock: clock})
		for _, c := range fd.DefaultCities() {
			c.Restaurants, c.Riders = 40, 5
			p.LaunchCity(c)
		}
		e, _ := p.Engine("blr")
		var r fd.Restaurant
		for _, x := range p.SortedRestaurants("blr") {
			if x.OpenAt(fd.Epoch) {
				r = x
				break
			}
		}
		o, _, err := e.PlaceOrder(fd.PlaceRequest{CustomerID: "c", RestaurantID: r.ID, Lines: []fd.Line{{ItemID: r.Menu[0].ID, Qty: 1}},
			Drop: fd.Offset(r.Loc, 1, 0), IdempotencyKey: "k"})
		if err != nil {
			t.Fatal(err)
		}
		clock.Advance(10 * time.Second)
		p.Tick()
		p.SetRegion("south", false)
		clock.Advance(4 * time.Minute)
		p.Tick()
		if failover {
			p.Failover("south")
		} else {
			p.SetRegion("south", true) // the region comes back by itself
		}
		clock.Advance(10 * time.Second)
		p.Tick()
		if _, err := e.Accept(r.ID, o.ID, 0); err != nil {
			g, _ := e.Get(o.ID)
			t.Fatalf("failover %v: the tablet is back 10 s later: %v (%s %s)", failover, err, g.State, g.Reason)
		}
	}
}
