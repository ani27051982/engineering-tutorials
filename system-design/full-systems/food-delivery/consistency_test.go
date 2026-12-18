// Unit tests for the pieces that keep money and stock consistent: coupons,
// inventory, the payment gateway with idempotency keys, the circuit
// breaker, the order state machine and the outbox.
//
// Author: Animesh Kumar Dubey

package delivery

import (
	"errors"
	"fmt"
	"sync"
	"testing"
	"time"
)

func TestCouponLimitsUnderConcurrency(t *testing.T) {
	s := NewCoupons()
	s.Add(Coupon{Code: "RUSH", PercentOff: 10, MaxDiscount: 5000, TotalLimit: 100, PerCustomer: 2})
	var wg sync.WaitGroup
	var mu sync.Mutex
	ok := 0
	for i := 0; i < 400; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			if s.Redeem("RUSH", fmt.Sprintf("c%d", i%150), fmt.Sprintf("o%d", i)) == nil {
				mu.Lock()
				ok++
				mu.Unlock()
			}
		}(i)
	}
	wg.Wait()
	if ok != 100 || s.Used("RUSH") != 100 || s.ActiveRedemptions("RUSH") != 100 {
		t.Fatalf("ok %d used %d active %d", ok, s.Used("RUSH"), s.ActiveRedemptions("RUSH"))
	}
}

func TestCouponPerCustomerIdempotencyAndRelease(t *testing.T) {
	s := NewCoupons()
	s.Add(Coupon{Code: "WELCOME50", PercentOff: 50, TotalLimit: 10, PerCustomer: 1})
	if err := s.Redeem("WELCOME50", "c1", "o1"); err != nil {
		t.Fatal(err)
	}
	if err := s.Redeem("WELCOME50", "c1", "o1"); err != nil || s.Used("WELCOME50") != 1 {
		t.Fatal("redeeming again for the same order is a no-op")
	}
	if err := s.Redeem("WELCOME50", "c1", "o2"); !errors.Is(err, ErrCouponUsed) {
		t.Fatalf("second order of the same customer: %v", err)
	}
	s.Release("o1")
	s.Release("o1")
	if s.Used("WELCOME50") != 0 {
		t.Fatal("release is idempotent")
	}
	if err := s.Redeem("WELCOME50", "c1", "o2"); err != nil {
		t.Fatal("after a cancelled order the customer may use it again")
	}
	if err := s.Redeem("NOPE", "c1", "o3"); !errors.Is(err, ErrCouponUnknown) {
		t.Fatal("unknown code")
	}
}

func TestInventoryAllOrNothingIdempotentAndConcurrent(t *testing.T) {
	inv := NewInventory()
	inv.Set("r1", "thali", 10)
	inv.Set("r1", "biryani", 1)
	if err := inv.Reserve("o1", "r1", []Line{{ItemID: "thali", Qty: 2}, {ItemID: "biryani", Qty: 2}}); !errors.Is(err, ErrSoldOut) {
		t.Fatal("not enough biryani")
	}
	if n, _ := inv.Left("r1", "thali"); n != 10 {
		t.Fatal("a failed cart takes nothing")
	}
	if err := inv.Reserve("o2", "r1", []Line{{ItemID: "plain-dosa", Qty: 3}}); err != nil {
		t.Fatal("items without a limit always succeed")
	}
	var wg sync.WaitGroup
	var mu sync.Mutex
	sold := 0
	for i := 0; i < 50; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			if inv.Reserve(fmt.Sprintf("p%d", i), "r1", []Line{{ItemID: "thali", Qty: 1}}) == nil {
				mu.Lock()
				sold++
				mu.Unlock()
			}
		}(i)
	}
	wg.Wait()
	initial, left, held := inv.Totals()
	if sold != 10 || left != 1 || initial != left+held {
		t.Fatalf("sold %d, totals %d %d %d", sold, initial, left, held)
	}
	one := NewInventory()
	one.Set("r1", "thali", 1)
	if err := one.Reserve("x", "r1", []Line{{ItemID: "thali", Qty: 1}}); err != nil {
		t.Fatal(err)
	}
	if err := one.Reserve("x", "r1", []Line{{ItemID: "thali", Qty: 1}}); err != nil {
		t.Fatal("a retry of the same order succeeds without taking again")
	}
	one.Release("x")
	one.Release("x")
	if n, _ := one.Left("r1", "thali"); n != 1 {
		t.Fatalf("release gives back once, left %d", n)
	}
	_ = one.Reserve("x", "r1", []Line{{ItemID: "thali", Qty: 1}})
	if n, _ := one.Left("r1", "thali"); n != 1 {
		t.Fatal("a late retry after release must not take again")
	}
}

func TestGatewayIdempotencyKeys(t *testing.T) {
	g := NewFakeGateway()
	g.Plan = func(key string, attempt int) GatewayOutcome {
		if attempt == 1 {
			return OutcomeTimeoutAfterCharge
		}
		return OutcomeOK
	}
	if _, _, err := g.Charge("o1", "o1:charge", 1000); !errors.Is(err, ErrGatewayTimeout) {
		t.Fatal("first attempt times out after charging")
	}
	id, _, err := g.Charge("o1", "o1:charge", 1000)
	if err != nil || id == "" || len(g.ChargesFor("o1")) != 1 {
		t.Fatalf("retry with the same key returns the same charge: %v", err)
	}
	g.Plan = nil
	if _, none, _, err := g.Refund("o1:refund", "o1:charge", 1000); none || err != nil {
		t.Fatal("refund")
	}
	_, _, _, _ = g.Refund("o1:refund", "o1:charge", 1000)
	if tt := g.Totals(); tt.Refunded != 1000 || tt.Captured != 1000 || tt.DoubleCharged != 0 {
		t.Fatalf("totals %+v", tt)
	}
	if _, none, _, _ := g.Refund("o9:refund", "o9:charge", 1000); !none {
		t.Fatal("refunding a charge that never happened says so")
	}
	g.Plan = func(string, int) GatewayOutcome { return OutcomeDecline }
	if _, _, err := g.Charge("o2", "o2:charge", 1000); !errors.Is(err, ErrDeclined) {
		t.Fatal("decline")
	}
	g.Plan = nil
	if _, _, err := g.Charge("o2", "o2:charge", 1000); !errors.Is(err, ErrDeclined) {
		t.Fatal("a declined key stays declined")
	}
}

func TestBreakerOpensProbesAndCloses(t *testing.T) {
	b := Breaker{Threshold: 3, OpenFor: 30 * time.Second}
	now := Epoch
	for i := 0; i < 3; i++ {
		if !b.Allow(now) {
			t.Fatal("closed allows")
		}
		b.Record(now, false)
	}
	if b.State(now) != "open" || b.Allow(now.Add(10*time.Second)) {
		t.Fatal("open after 3 failures")
	}
	later := now.Add(31 * time.Second)
	if !b.Allow(later) || b.Allow(later) {
		t.Fatal("half open lets exactly one probe through")
	}
	b.Record(later, false)
	if b.State(later) != "open" || b.Opened != 2 {
		t.Fatal("a failed probe opens again")
	}
	end := later.Add(31 * time.Second)
	b.Allow(end)
	b.Record(end, true)
	if b.State(end) != "closed" || !b.Allow(end) {
		t.Fatal("a good probe closes")
	}
}

func TestPaymentClientTimesOutSlowCalls(t *testing.T) {
	g := NewFakeGateway()
	g.Latency = func(string, int) time.Duration { return 3 * time.Second }
	p := NewPaymentClient(g)
	_, lat, err := p.Charge(Epoch, "o1", "o1:charge", 500)
	if !errors.Is(err, ErrGatewayTimeout) || lat != 2*time.Second {
		t.Fatalf("slow call: %v %v", lat, err)
	}
	if len(g.ChargesFor("o1")) != 1 {
		t.Fatal("the gateway did charge: only the order's key keeps the retry from charging twice")
	}
}

func TestStateMachine(t *testing.T) {
	legal := [][2]State{{Placed, Accepted}, {Accepted, Preparing}, {Preparing, Ready}, {Ready, PickedUp}, {PickedUp, Delivered},
		{Placed, Cancelled}, {PickedUp, Cancelled}, {Cancelled, Refunded}}
	for _, l := range legal {
		if !CanMove(l[0], l[1]) {
			t.Errorf("%s -> %s should be legal", l[0], l[1])
		}
	}
	for _, l := range [][2]State{{Placed, Ready}, {Delivered, Cancelled}, {Refunded, Placed}, {Ready, Preparing}, {Cancelled, Delivered}} {
		if CanMove(l[0], l[1]) {
			t.Errorf("%s -> %s should be illegal", l[0], l[1])
		}
	}
	o := &Order{State: Placed, PlacedAt: Epoch}
	if err := o.move(Delivered, Epoch, ""); !errors.Is(err, ErrIllegalTransition) {
		t.Fatal("illegal move rejected")
	}
	for _, c := range []struct {
		state    State
		payment  string
		terminal bool
	}{{Delivered, PayCaptured, true}, {Refunded, PayRefunded, true}, {Cancelled, PayFailed, true}, {Cancelled, PayNone, true},
		{Cancelled, PayRefundPending, false}, {PickedUp, PayCaptured, false}} {
		o := Order{State: c.state, Payment: c.payment}
		if o.Terminal() != c.terminal {
			t.Errorf("%s/%s terminal=%v", c.state, c.payment, !c.terminal)
		}
	}
}

func TestOutboxRelayCrashRedeliversAndInboxDedupes(t *testing.T) {
	ob := NewOutbox("blr")
	for i := 0; i < 5; i++ {
		ob.Append(fmt.Sprintf("o%d", i), "order.placed", Epoch, nil)
	}
	n := NewNotifier()
	r := &Relay{Consumers: []Consumer{n}, Batch: 3, CrashAfterSend: true}
	r.Run(ob)
	if ob.Backlog() != 5 {
		t.Fatalf("a crash before marking keeps the batch pending, backlog %d", ob.Backlog())
	}
	r.Run(ob)
	if ob.Backlog() != 0 || n.Total != 5 || n.Inbox.Duplicates != 3 || r.Crashes != 1 {
		t.Fatalf("backlog %d sent %d dups %d crashes %d", ob.Backlog(), n.Total, n.Inbox.Duplicates, r.Crashes)
	}
}
