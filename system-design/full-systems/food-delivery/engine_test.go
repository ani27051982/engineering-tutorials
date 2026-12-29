// Unit tests for the order engine: the saga, its compensations and its
// timers, on a virtual clock.
//
// Author: Animesh Kumar Dubey

package delivery

import (
	"errors"
	"log/slog"
	"math"
	"strings"
	"testing"
	"time"
)

type testCity struct {
	clock *ManualClock
	gw    *FakeGateway
	e     *Engine
	r     Restaurant
	seq   int64
	quiet map[string]bool
	pos   map[string]Point
}

func newTestCity(t *testing.T) *testCity {
	t.Helper()
	c := &testCity{clock: NewManualClock(Epoch), gw: NewFakeGateway(), r: testRestaurant(), quiet: map[string]bool{}, pos: map[string]Point{}}
	c.r.Menu = append(c.r.Menu, MenuItem{ID: "i09", Name: "Thali (limited)", Price: 34900, Stock: 2})
	cat := NewCatalogue(8)
	cat.Add(c.r)
	c.e = NewEngine("Bengaluru", "blr", DefaultEngineConfig(), EngineDeps{Catalogue: cat, Gateway: c.gw, Clock: c.clock})
	c.e.SetupLimited(c.r.ID, "i09", 2)
	c.e.Coupons.Add(Coupon{Code: "HALF", PercentOff: 50, MaxDiscount: 10000, TotalLimit: 1})
	return c
}

func (c *testCity) rider(id string, p Point) {
	c.pos[id] = p
	c.e.RegisterRider(id, p)
}

func (c *testCity) run(d time.Duration) {
	for t := time.Duration(0); t < d; t += 10 * time.Second {
		c.clock.Advance(10 * time.Second)
		c.seq++
		for id, p := range c.pos {
			if !c.quiet[id] {
				_, _ = c.e.Location(id, p, c.seq)
			}
		}
		c.e.Tick()
	}
}

func (c *testCity) place(t *testing.T, key, coupon string, lines ...Line) Order {
	t.Helper()
	o, _, err := c.e.PlaceOrder(PlaceRequest{CustomerID: "cust-" + key, RestaurantID: c.r.ID, Lines: lines, Drop: koramangala, Coupon: coupon, IdempotencyKey: key})
	if err != nil {
		t.Fatal(err)
	}
	return o
}

func (c *testCity) get(id string) Order {
	o, _ := c.e.Get(id)
	return o
}

func (c *testCity) moneyBalances() bool {
	var delivered Money
	for _, o := range c.e.Orders() {
		if o.State == Delivered {
			delivered += o.Quote.Total
		}
	}
	g := c.gw.Totals()
	return g.Captured-g.Refunded == delivered && g.DoubleCharged == 0
}

func TestSagaHappyPath(t *testing.T) {
	c := newTestCity(t)
	c.rider("d1", Offset(c.r.Loc, 2.5, 0))
	o := c.place(t, "k1", "HALF", Line{ItemID: "i01", Qty: 1})
	if o.State != Placed || o.Payment != PayPending || o.Quote.Discount == 0 {
		t.Fatalf("%+v", o)
	}
	if _, err := c.e.Accept(c.r.ID, o.ID, 0); !errors.Is(err, ErrNotPaid) {
		t.Fatal("a restaurant cannot accept an unpaid order")
	}
	c.run(10 * time.Second)
	if c.get(o.ID).Payment != PayCaptured {
		t.Fatal("captured")
	}
	if _, err := c.e.Accept("blr-other", o.ID, 0); !errors.Is(err, ErrWrongActor) && !errors.Is(err, ErrNotFound) {
		t.Fatal("another restaurant cannot accept it")
	}
	a, err := c.e.Accept(c.r.ID, o.ID, 0)
	if err != nil || a.State != Preparing {
		t.Fatal(err)
	}
	c.run(10 * time.Minute)
	got := c.get(o.ID)
	if got.RiderID != "d1" {
		t.Fatalf("assigned before the food is ready: rider %q", got.RiderID)
	}
	if _, err := c.e.Pickup("d1", o.ID); !errors.Is(err, ErrTooLate) {
		t.Fatal("cannot pick up food that is not ready")
	}
	c.run(5 * time.Minute)
	if _, err := c.e.MarkReady(c.r.ID, o.ID); err != nil {
		t.Fatal(err)
	}
	if _, err := c.e.Pickup("d2", o.ID); !errors.Is(err, ErrWrongActor) {
		t.Fatal("only the assigned rider picks up")
	}
	if _, err := c.e.Pickup("d1", o.ID); err != nil {
		t.Fatal(err)
	}
	c.run(5 * time.Minute)
	d, err := c.e.Deliver("d1", o.ID)
	if err != nil || d.State != Delivered || !d.Terminal() {
		t.Fatal(err)
	}
	want := []State{Accepted, Preparing, Ready, PickedUp, Delivered}
	for i, tr := range d.History {
		if tr.To != want[i] {
			t.Fatalf("history %+v", d.History)
		}
	}
	if !c.moneyBalances() || c.e.Coupons.Used("HALF") != 1 {
		t.Fatal("money and coupon")
	}
	if got := c.e.Calib.Stats(); got.N != 1 {
		t.Fatal("the delivery feeds calibration")
	}
}

func TestIdempotentPlaceOrder(t *testing.T) {
	c := newTestCity(t)
	a := c.place(t, "k1", "", Line{ItemID: "i09", Qty: 1})
	b, replay, err := c.e.PlaceOrder(PlaceRequest{CustomerID: "cust-k1", RestaurantID: c.r.ID, Lines: []Line{{ItemID: "i09", Qty: 1}}, Drop: koramangala, IdempotencyKey: "k1"})
	if err != nil || !replay || b.ID != a.ID || len(c.e.Orders()) != 1 {
		t.Fatal("same customer and key: same order")
	}
	if left, _ := c.e.Inv.Left(c.r.ID, "i09"); left != 1 {
		t.Fatal("the replay took no stock")
	}
	other, replay, _ := c.e.PlaceOrder(PlaceRequest{CustomerID: "cust-other", RestaurantID: c.r.ID, Lines: []Line{{ItemID: "i01", Qty: 1}}, Drop: koramangala, IdempotencyKey: "k1"})
	if replay || other.ID == a.ID {
		t.Fatal("keys are per customer")
	}
}

func TestPlaceOrderRefusals(t *testing.T) {
	c := newTestCity(t)
	req := func(mod func(*PlaceRequest)) error {
		r := PlaceRequest{CustomerID: "c", RestaurantID: c.r.ID, Lines: []Line{{ItemID: "i01", Qty: 1}}, Drop: koramangala}
		mod(&r)
		_, _, err := c.e.PlaceOrder(r)
		return err
	}
	if err := req(func(r *PlaceRequest) { r.Drop = Offset(c.r.Loc, 6, 0) }); !errors.Is(err, ErrNotServiceable) {
		t.Fatal("outside the radius")
	}
	if err := req(func(r *PlaceRequest) { r.Lines = []Line{{ItemID: "i09", Qty: 3}} }); !errors.Is(err, ErrSoldOut) {
		t.Fatal("only 2 thalis")
	}
	if err := req(func(r *PlaceRequest) { r.Coupon = "BOGUS" }); !errors.Is(err, ErrCouponUnknown) {
		t.Fatal("unknown coupon")
	}
	c.clock.Set(Epoch.Add(5 * time.Hour)) // 00:30
	if err := req(func(*PlaceRequest) {}); !errors.Is(err, ErrClosed) {
		t.Fatal("closed")
	}
	if len(c.e.Orders()) != 0 {
		t.Fatal("refused orders leave nothing behind")
	}
}

func TestCompensationRejectAfterPayment(t *testing.T) {
	c := newTestCity(t)
	o := c.place(t, "k1", "HALF", Line{ItemID: "i09", Qty: 2})
	c.run(10 * time.Second)
	if _, err := c.e.Reject(c.r.ID, o.ID, "out of rice"); err != nil {
		t.Fatal(err)
	}
	if left, _ := c.e.Inv.Left(c.r.ID, "i09"); left != 2 || c.e.Coupons.Used("HALF") != 0 {
		t.Fatal("stock and coupon go back at once")
	}
	c.run(10 * time.Second)
	g := c.get(o.ID)
	if g.State != Refunded || g.Payment != PayRefunded || !c.moneyBalances() {
		t.Fatalf("%+v", g)
	}
}

func TestCompensationDeclineAndCustomerCancel(t *testing.T) {
	c := newTestCity(t)
	c.gw.Plan = func(key string, _ int) GatewayOutcome {
		if key == "blr-o000001:charge" {
			return OutcomeDecline
		}
		return OutcomeOK
	}
	a := c.place(t, "k1", "", Line{ItemID: "i09", Qty: 1})
	b := c.place(t, "k2", "", Line{ItemID: "i01", Qty: 1})
	cb, err := c.e.Cancel("cust-k2", b.ID)
	if err != nil || cb.Payment != PayNone || !cb.Terminal() {
		t.Fatal("cancel before any charge needs no refund")
	}
	if _, err := c.e.Cancel("someone-else", a.ID); !errors.Is(err, ErrWrongActor) {
		t.Fatal("only the customer cancels")
	}
	c.run(10 * time.Second)
	g := c.get(a.ID)
	if g.State != Cancelled || g.Payment != PayFailed || !g.Terminal() {
		t.Fatalf("%+v", g)
	}
	if left, _ := c.e.Inv.Left(c.r.ID, "i09"); left != 2 || c.gw.Totals().Charges != 0 {
		t.Fatal("nothing taken")
	}
}

func TestTimeoutAfterChargeRetriesWithTheSameKey(t *testing.T) {
	c := newTestCity(t)
	c.gw.Plan = func(_ string, attempt int) GatewayOutcome {
		if attempt == 1 {
			return OutcomeTimeoutAfterCharge
		}
		return OutcomeOK
	}
	o := c.place(t, "k1", "", Line{ItemID: "i01", Qty: 1})
	c.run(time.Minute)
	g := c.get(o.ID)
	if g.Payment != PayCaptured || g.PayAttempts != 2 || len(c.gw.ChargesFor(o.ID)) != 1 {
		t.Fatalf("payment %s attempts %d charges %d", g.Payment, g.PayAttempts, len(c.gw.ChargesFor(o.ID)))
	}
}

func TestGivingUpOnPaymentRefundsWhateverWasCharged(t *testing.T) {
	c := newTestCity(t)
	c.gw.Latency = func(key string, _ int) time.Duration {
		if key == "blr-o000001:charge" {
			return 5 * time.Second // charged, but the answer always comes after the client's timeout
		}
		return 300 * time.Millisecond
	}
	o := c.place(t, "k1", "", Line{ItemID: "i01", Qty: 1})
	c.run(5 * time.Minute)
	g := c.get(o.ID)
	if g.Reason != "payment_unavailable" || g.State != Refunded || !c.moneyBalances() {
		t.Fatalf("%+v %+v", g, c.gw.Totals())
	}
}

func TestAcceptTimeoutAutoRejects(t *testing.T) {
	c := newTestCity(t)
	o := c.place(t, "k1", "", Line{ItemID: "i01", Qty: 1})
	c.run(3 * time.Minute)
	if c.get(o.ID).State != Placed {
		t.Fatal("still inside the window")
	}
	c.run(30 * time.Second)
	g := c.get(o.ID)
	if g.Reason != "restaurant_timeout" || g.State != Refunded {
		t.Fatalf("%+v", g)
	}
	if _, err := c.e.Accept(c.r.ID, o.ID, 0); !errors.Is(err, ErrTooLate) {
		t.Fatal("a late accept is refused")
	}
}

func TestSilentRiderIsReplacedThenLostAfterPickup(t *testing.T) {
	c := newTestCity(t)
	c.rider("d1", Offset(c.r.Loc, 2.5, 0))
	c.rider("d2", Offset(c.r.Loc, -2.5, 0))
	o := c.place(t, "k1", "", Line{ItemID: "i01", Qty: 1})
	c.run(10 * time.Second)
	_, _ = c.e.Accept(c.r.ID, o.ID, 0)
	c.run(5 * time.Minute)
	first := c.get(o.ID).RiderID
	if first == "" {
		t.Fatal("assigned")
	}
	c.quiet[first] = true
	c.run(2 * time.Minute)
	second := c.get(o.ID).RiderID
	if second == "" || second == first || c.e.Stats().RiderReassigned != 1 {
		t.Fatalf("reassigned from %s to %q", first, second)
	}
	c.run(10 * time.Minute)
	_, _ = c.e.MarkReady(c.r.ID, o.ID)
	if _, err := c.e.Pickup(second, o.ID); err != nil {
		t.Fatal(err)
	}
	c.quiet[second] = true
	c.run(10*time.Minute + 20*time.Second)
	g := c.get(o.ID)
	if g.Reason != "rider_lost" || g.State != Refunded || !c.moneyBalances() {
		t.Fatalf("%+v", g)
	}
}

func TestNoRiderTimeoutRefunds(t *testing.T) {
	c := newTestCity(t)
	o := c.place(t, "k1", "", Line{ItemID: "i01", Qty: 1})
	c.run(10 * time.Second)
	_, _ = c.e.Accept(c.r.ID, o.ID, 0)
	c.run(44 * time.Minute)
	if c.get(o.ID).State == Refunded {
		t.Fatal("too early")
	}
	c.run(2 * time.Minute)
	if g := c.get(o.ID); g.Reason != "no_rider" || g.State != Refunded {
		t.Fatalf("%+v", g)
	}
}

func TestWatchWakesOnChangeAndTrackShowsRider(t *testing.T) {
	c := newTestCity(t)
	c.rider("d1", Offset(c.r.Loc, 2.5, 0))
	o := c.place(t, "k1", "", Line{ItemID: "i01", Qty: 1})
	ch, ver, err := c.e.Watch(o.ID)
	if err != nil || ver != 1 {
		t.Fatal(err)
	}
	c.run(10 * time.Second)
	select {
	case <-ch:
	default:
		t.Fatal("payment wakes the watcher")
	}
	_, _ = c.e.Accept(c.r.ID, o.ID, 0)
	c.run(5 * time.Minute)
	v, _ := c.e.Track(o.ID)
	if v.Rider == nil || v.Rider.ID != "d1" || v.ETAMin <= 0 {
		t.Fatalf("%+v", v)
	}
}

// A kitchen that never marks the food ready, or a rider who keeps pinging and
// never presses deliver, must not leave an order open for ever.
func TestOrderOverdueAfterTwoHoursIsRefunded(t *testing.T) {
	for _, pickedUp := range []bool{false, true} {
		c := newTestCity(t)
		c.rider("d1", Offset(c.r.Loc, 2.5, 0))
		o := c.place(t, "k1", "", Line{ItemID: "i01", Qty: 1})
		c.run(10 * time.Second)
		_, _ = c.e.Accept(c.r.ID, o.ID, 0)
		c.run(10 * time.Minute)
		if c.get(o.ID).RiderID != "d1" {
			t.Fatal("assigned")
		}
		if pickedUp {
			_, _ = c.e.MarkReady(c.r.ID, o.ID)
			if _, err := c.e.Pickup("d1", o.ID); err != nil {
				t.Fatal(err)
			}
		}
		c.run(109 * time.Minute)
		if c.get(o.ID).State == Refunded {
			t.Fatal("too early")
		}
		c.run(2 * time.Minute)
		if g := c.get(o.ID); g.Reason != "overdue" || g.State != Refunded || !c.moneyBalances() {
			t.Fatalf("picked up %v: %s %s", pickedUp, g.State, g.Reason)
		}
		if tasks, _ := c.e.Assignments("d1"); len(tasks) != 0 {
			t.Fatal("the rider is free again")
		}
	}
}

// A rider whose last ping is minutes old would lose the order again at the
// next tick, so dispatch does not offer it to them.
func TestSilentFreeRiderGetsNoOrder(t *testing.T) {
	c := newTestCity(t)
	c.rider("d1", c.r.Loc) // at the counter: worth sending 4 minutes before the food is ready
	o := c.place(t, "k1", "", Line{ItemID: "i01", Qty: 1})
	c.run(10 * time.Second)
	_, _ = c.e.Accept(c.r.ID, o.ID, 0) // ready in 15 minutes
	c.run(9 * time.Minute)
	c.quiet["d1"] = true
	c.run(3 * time.Minute)
	if g := c.get(o.ID); g.RiderID != "" || c.e.Stats().RiderReassigned != 0 {
		t.Fatalf("given to a rider silent for minutes: rider %q, taken away again %d times", g.RiderID, c.e.Stats().RiderReassigned)
	}
	c.quiet["d1"] = false
	c.run(time.Minute)
	if c.get(o.ID).RiderID != "d1" {
		t.Fatal("the rider is back and gets the order")
	}
}

func TestExpectedTotalStopsAHigherCharge(t *testing.T) {
	c := newTestCity(t)
	req := PlaceRequest{CustomerID: "z", RestaurantID: c.r.ID, Lines: []Line{{ItemID: "i01", Qty: 1}}, Drop: koramangala, IdempotencyKey: "z"}
	q, err := c.e.Quote(req)
	if err != nil {
		t.Fatal(err)
	}
	for i := 0; i < 6; i++ { // six orders wait and no rider is free: surge
		c.place(t, string(rune('a'+i)), "", Line{ItemID: "i01", Qty: 1})
	}
	c.run(10 * time.Second)
	for _, o := range c.e.Orders() {
		_, _ = c.e.Accept(c.r.ID, o.ID, 0)
	}
	c.run(30 * time.Second)
	req.ExpectedTotal = q.Total
	if _, _, err := c.e.PlaceOrder(req); !errors.Is(err, ErrPriceChanged) {
		t.Fatalf("the customer saw %d and must not be charged more: %v", q.Total, err)
	}
	q2, _ := c.e.Quote(req)
	req.ExpectedTotal = q2.Total
	if o, _, err := c.e.PlaceOrder(req); err != nil || o.Quote.Total != q2.Total || q2.Total <= q.Total {
		t.Fatalf("the new total is accepted: %v", err)
	}
}

func TestEveryTransitionIsLogged(t *testing.T) {
	c := newTestCity(t)
	var sb strings.Builder
	c.e.log = slog.New(slog.NewJSONHandler(&sb, nil))
	c.rider("d1", Offset(c.r.Loc, 2, 0))
	a := c.place(t, "k1", "", Line{ItemID: "i01", Qty: 1})
	b := c.place(t, "k2", "", Line{ItemID: "i01", Qty: 1})
	c.run(10 * time.Second)
	_, _ = c.e.Accept(c.r.ID, a.ID, 0)
	_, _ = c.e.Reject(c.r.ID, b.ID, "out of rice")
	c.run(15 * time.Minute)
	_, _ = c.e.MarkReady(c.r.ID, a.ID)
	_, _ = c.e.Pickup("d1", a.ID)
	_, _ = c.e.Deliver("d1", a.ID)
	for _, want := range []string{"order placed", "payment captured", "order accepted", "rider assigned", "order ready",
		"order picked up", "order delivered", "order cancelled", "order refunded"} {
		if !strings.Contains(sb.String(), `"msg":"`+want+`"`) {
			t.Errorf("no log line %q", want)
		}
	}
	if !strings.Contains(sb.String(), `"reason":"out of rice"`) {
		t.Error("the reason is logged")
	}
}

func TestLocationMustBeOnEarth(t *testing.T) {
	c := newTestCity(t)
	c.rider("d1", c.r.Loc)
	for _, p := range []Point{{Lat: 91}, {Lng: -181}, {Lat: math.NaN()}, {Lng: math.Inf(1)}} {
		if _, err := c.e.Location("d1", p, 5); !errors.Is(err, ErrBadLocation) {
			t.Errorf("ping from %v: %v", p, err)
		}
		req := PlaceRequest{CustomerID: "c", RestaurantID: c.r.ID, Lines: []Line{{ItemID: "i01", Qty: 1}}, Drop: p}
		if _, _, err := c.e.PlaceOrder(req); !errors.Is(err, ErrBadLocation) {
			t.Errorf("order to %v: %v", p, err)
		}
		if _, err := c.e.Quote(req); !errors.Is(err, ErrBadLocation) {
			t.Errorf("quote to %v: %v", p, err)
		}
	}
}
