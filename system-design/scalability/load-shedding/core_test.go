// Unit tests for the admission controller (Core): every strategy is a
// Config, so each test builds a tiny Core and drives it with explicit times.
//
// Author: Animesh Kumar Dubey

package shedding

import (
	"testing"
	"time"
)

func at(ms float64) time.Time { return Epoch.Add(time.Duration(ms * float64(time.Millisecond))) }

func req(id string, class Class, cost float64) *Request {
	return &Request{ID: id, Class: class, Tenant: "t1", Cost: cost}
}

func TestValidate(t *testing.T) {
	bad := []Config{
		{Workers: 0},
		{Workers: 1, MaxQueue: -1, Priority: true},
		{Workers: 1, MaxQueue: -1, TenantBurst: 1},
		{Workers: 1, MaxQueue: -1, ExpensiveCost: 5},
		{Workers: 1, CoDel: true, Target: time.Second, Interval: time.Millisecond},
	}
	for i, c := range bad {
		if _, err := NewCore(c); err == nil {
			t.Errorf("config %d: want an error", i)
		}
	}
	c := MustCore(Config{Workers: 2, MaxQueue: 3, CoDel: true}).Config()
	if c.Target != 5*time.Millisecond || c.Interval != 100*time.Millisecond {
		t.Fatalf("CoDel defaults not filled: %v %v", c.Target, c.Interval)
	}
	if c.ClassLimits != DefaultClassLimits {
		t.Fatalf("class limits default not filled: %v", c.ClassLimits)
	}
	if c.Capacity() != 5 {
		t.Fatalf("capacity = %d, want 5", c.Capacity())
	}
	if (Config{Workers: 1, MaxQueue: -1}).Capacity() != 0 {
		t.Fatal("unbounded capacity must be 0")
	}
}

func TestUnboundedQueueNeverRefuses(t *testing.T) {
	c := MustCore(Config{Workers: 1, MaxQueue: -1})
	for i := 0; i < 1000; i++ {
		if a := c.Arrive(req("r", Normal, 1), at(0)); a.Decision == Rejected {
			t.Fatalf("request %d rejected without a limit", i)
		}
	}
	if c.Busy() != 1 || c.Queued() != 999 {
		t.Fatalf("busy %d queued %d", c.Busy(), c.Queued())
	}
}

func TestMaxInFlightRejectsFastWhenFull(t *testing.T) {
	c := MustCore(Config{Workers: 2, MaxQueue: 1})
	want := []Decision{Admitted, Admitted, Queued, Rejected}
	reqs := make([]*Request, len(want))
	for i, w := range want {
		reqs[i] = req("r", Normal, 1)
		a := c.Arrive(reqs[i], at(0))
		if a.Decision != w {
			t.Fatalf("request %d: %v, want %v", i, a.Decision, w)
		}
		if w == Rejected && a.Reason != ReasonConcurrency {
			t.Fatalf("reason %q", a.Reason)
		}
	}
	next, dropped := c.Release(reqs[0], at(5))
	if next != reqs[2] || len(dropped) != 0 {
		t.Fatalf("release started %v, dropped %v", next, dropped)
	}
	cs := c.Counters()
	if cs.Arrived[Normal] != 4 || cs.Started[Normal] != 3 || cs.ShedTotal() != 1 {
		t.Fatalf("counters %+v", cs)
	}
}

func TestDeadlineRefusedAtArrivalWhenCostDoesNotFit(t *testing.T) {
	c := MustCore(Config{Workers: 1, MaxQueue: 4, Deadlines: true, CostUnit: 10 * time.Millisecond})
	r := req("search", Normal, 6) // needs 60 ms
	r.Deadline = at(50)
	if a := c.Arrive(r, at(0)); a.Decision != Rejected || a.Reason != ReasonDeadline {
		t.Fatalf("got %v %q, want rejected deadline", a.Decision, a.Reason)
	}
	ok := req("browse", Normal, 1)
	ok.Deadline = at(50)
	if a := c.Arrive(ok, at(0)); a.Decision != Admitted {
		t.Fatalf("a request that fits was %v", a.Decision)
	}
}

func TestDeadlineDropsQueuedRequestBeforeStartingIt(t *testing.T) {
	c := MustCore(Config{Workers: 1, MaxQueue: 4, Deadlines: true, CostUnit: 10 * time.Millisecond})
	first := req("a", Normal, 1)
	c.Arrive(first, at(0))
	late := req("b", Normal, 1)
	late.Deadline = at(30)
	if a := c.Arrive(late, at(0)); a.Decision != Queued {
		t.Fatalf("got %v", a.Decision)
	}
	next, dropped := c.Release(first, at(25)) // 25 + 10 > 30: cannot finish
	if next != nil || len(dropped) != 1 || dropped[0].Reason != ReasonDeadline {
		t.Fatalf("next %v dropped %+v", next, dropped)
	}
	if c.Queued() != 0 {
		t.Fatalf("queued %d", c.Queued())
	}
}

func TestCoDelUsesTargetOnlyWhileTheQueueStands(t *testing.T) {
	c := MustCore(Config{Workers: 1, MaxQueue: 10, CoDel: true, Target: 5 * time.Millisecond, Interval: 100 * time.Millisecond})
	busy := req("busy", Normal, 1)
	c.Arrive(busy, at(0))
	c.Arrive(req("q1", Normal, 1), at(1))
	if c.Standing(at(50)) || c.MaxWait(at(50)) != 100*time.Millisecond {
		t.Fatal("a queue younger than Interval is not standing")
	}
	if !c.Standing(at(150)) || c.MaxWait(at(150)) != 5*time.Millisecond {
		t.Fatal("a queue non-empty for longer than Interval is standing")
	}
	// q1 waited 149 ms > Target: it is dropped instead of started.
	next, dropped := c.Release(busy, at(150))
	if next != nil || len(dropped) != 1 || dropped[0].Reason != ReasonQueueTimeout {
		t.Fatalf("next %v dropped %+v", next, dropped)
	}
	if c.Standing(at(151)) {
		t.Fatal("an empty queue is not standing")
	}
}

func TestAdaptiveLIFOServesNewestWhileStanding(t *testing.T) {
	cfg := Config{Workers: 1, MaxQueue: 10, AdaptiveLIFO: true, Interval: 100 * time.Millisecond}
	c := MustCore(cfg)
	busy := req("busy", Normal, 1)
	c.Arrive(busy, at(0))
	old, young := req("old", Normal, 1), req("young", Normal, 1)
	c.Arrive(old, at(1))
	c.Arrive(young, at(2))
	if next, _ := c.Release(busy, at(50)); next != old {
		t.Fatalf("not standing yet: want FIFO, got %s", next.ID)
	}
	c2 := MustCore(cfg)
	busy2 := req("busy", Normal, 1)
	c2.Arrive(busy2, at(0))
	old2, young2 := req("old", Normal, 1), req("young", Normal, 1)
	c2.Arrive(old2, at(1))
	c2.Arrive(young2, at(2))
	if next, _ := c2.Release(busy2, at(200)); next != young2 {
		t.Fatalf("standing: want LIFO, got %s", next.ID)
	}
}

func TestPriorityServesCriticalFirstAndEvictsNewestLowest(t *testing.T) {
	c := MustCore(Config{Workers: 1, MaxQueue: 3, Priority: true, ClassLimits: [numClasses]float64{1, 1, 1, 1}})
	busy := req("busy", Normal, 1)
	c.Arrive(busy, at(0))
	b1, b2, n1 := req("bg1", Background, 1), req("bg2", Background, 1), req("n1", Normal, 1)
	c.Arrive(b1, at(1))
	c.Arrive(b2, at(2))
	c.Arrive(n1, at(3))
	crit := req("checkout", Critical, 2)
	a := c.Arrive(crit, at(4)) // the queue is full
	if a.Decision != Queued || len(a.Dropped) != 1 || a.Dropped[0].Req != b2 || a.Dropped[0].Reason != ReasonEvicted {
		t.Fatalf("got %v, dropped %+v", a.Decision, a.Dropped)
	}
	if next, _ := c.Release(busy, at(5)); next != crit {
		t.Fatalf("want checkout first, got %s", next.ID)
	}
	c.Arrive(req("n2", Normal, 1), at(6)) // the queue is full again: bg1, n1, n2
	// A background request cannot evict anything: nothing queued is less important.
	if a := c.Arrive(req("bg3", Background, 1), at(6)); a.Decision != Rejected || a.Reason != ReasonConcurrency {
		t.Fatalf("got %v %q", a.Decision, a.Reason)
	}
}

func TestClassBudgetsRefuseLessImportantClassesFirst(t *testing.T) {
	// capacity 10: retry may be admitted up to 5 held, background 6, normal 9, critical 10.
	c := MustCore(Config{Workers: 2, MaxQueue: 8, Priority: true})
	for i := 0; i < 5; i++ {
		c.Arrive(req("n", Normal, 1), at(0))
	}
	if a := c.Arrive(req("retry", Retry, 1), at(0)); a.Reason != ReasonClassBudget {
		t.Fatalf("retry at 5 held: %v %q", a.Decision, a.Reason)
	}
	if a := c.Arrive(req("bg", Background, 1), at(0)); a.Decision == Rejected {
		t.Fatalf("background at 5 held should fit: %q", a.Reason)
	}
	for i := 0; i < 3; i++ {
		c.Arrive(req("n", Normal, 1), at(0))
	}
	if a := c.Arrive(req("n", Normal, 1), at(0)); a.Reason != ReasonClassBudget {
		t.Fatalf("normal at 9 held: %v %q", a.Decision, a.Reason)
	}
	if a := c.Arrive(req("c", Critical, 1), at(0)); a.Decision != Queued {
		t.Fatalf("critical at 9 held: %v %q", a.Decision, a.Reason)
	}
}

func TestTenantFairShare(t *testing.T) {
	// capacity 8, burst 1: alone a tenant may hold 8, with two active 4 each.
	c := MustCore(Config{Workers: 4, MaxQueue: 4, TenantBurst: 1})
	other := &Request{ID: "o", Class: Normal, Tenant: "small", Cost: 1}
	c.Arrive(other, at(0))
	admitted := 0
	for i := 0; i < 8; i++ {
		r := &Request{ID: "b", Class: Normal, Tenant: "big", Cost: 1}
		if a := c.Arrive(r, at(0)); a.Decision != Rejected {
			admitted++
		} else if a.Reason != ReasonTenant {
			t.Fatalf("reason %q", a.Reason)
		}
	}
	if admitted != 4 {
		t.Fatalf("big tenant got %d slots, want 4", admitted)
	}
	if got := c.Snapshot(at(0)).Tenants; got["big"] != 4 || got["small"] != 1 {
		t.Fatalf("tenant table %v", got)
	}
}

func TestExpensiveRequestsShedFirst(t *testing.T) {
	c := MustCore(Config{Workers: 4, MaxQueue: 4, ExpensiveCost: 5, ExpensiveShedAt: 0.5})
	for i := 0; i < 4; i++ {
		c.Arrive(req("b", Normal, 1), at(0))
	}
	if a := c.Arrive(req("search", Normal, 6), at(0)); a.Reason != ReasonExpensive {
		t.Fatalf("got %v %q", a.Decision, a.Reason)
	}
	if a := c.Arrive(req("browse", Normal, 1), at(0)); a.Decision != Queued {
		t.Fatalf("a cheap request should still queue, got %v", a.Decision)
	}
}

func TestCancelRemovesQueuedRequestOnly(t *testing.T) {
	c := MustCore(Config{Workers: 1, MaxQueue: 2})
	running, waiting := req("run", Normal, 1), req("wait", Normal, 1)
	c.Arrive(running, at(0))
	c.Arrive(waiting, at(0))
	if c.Cancel(running, at(1)) {
		t.Fatal("a running request cannot be cancelled from the queue")
	}
	if !c.Cancel(waiting, at(1)) || c.Cancel(waiting, at(1)) {
		t.Fatal("cancel must succeed once")
	}
	if c.Queued() != 0 || c.Counters().Shed[Normal][ReasonCancelled] != 1 {
		t.Fatalf("queued %d counters %+v", c.Queued(), c.Counters())
	}
}

func TestSnapshotCountsQueueByClass(t *testing.T) {
	c := MustCore(Config{Workers: 1, MaxQueue: 4, CoDel: true})
	c.Arrive(req("a", Critical, 1), at(0))
	c.Arrive(req("b", Normal, 1), at(0))
	c.Arrive(req("c", Background, 1), at(0))
	s := c.Snapshot(at(10))
	if s.Busy != 1 || s.Queued != 2 || s.QueuedByClass["normal"] != 1 || s.QueuedByClass["background"] != 1 {
		t.Fatalf("snapshot %+v", s)
	}
	if s.OldestWaitMs != 10 || s.MaxWaitMs != 100 {
		t.Fatalf("waits %+v", s)
	}
}

func TestClassForAttemptAndParse(t *testing.T) {
	if ClassForAttempt(Normal, 2) != Retry || ClassForAttempt(Background, 3) != Retry {
		t.Fatal("retries of normal and background are demoted")
	}
	if ClassForAttempt(Critical, 2) != Critical || ClassForAttempt(Normal, 1) != Normal {
		t.Fatal("critical retries and first attempts keep their class")
	}
	for _, c := range Classes {
		if got, ok := ParseClass(c.String()); !ok || got != c {
			t.Fatalf("round trip of %v", c)
		}
	}
	if _, ok := ParseClass("vip"); ok {
		t.Fatal("unknown class parsed")
	}
}

func TestPresets(t *testing.T) {
	for _, name := range Strategies {
		cfg, err := Preset(name, 8, 5*time.Millisecond)
		if err != nil {
			t.Fatalf("%s: %v", name, err)
		}
		if _, err := NewCore(cfg); err != nil {
			t.Fatalf("%s: %v", name, err)
		}
	}
	if _, err := Preset("magic", 8, time.Millisecond); err == nil {
		t.Fatal("unknown preset accepted")
	}
	if MustPreset(StrategyNone, 8, time.Millisecond).Bounded() {
		t.Fatal("none must be unbounded")
	}
	full := MustPreset(StrategyFull, 8, time.Millisecond)
	if !full.Priority || !full.CoDel || !full.AdaptiveLIFO || !full.Deadlines || full.TenantBurst == 0 || full.ExpensiveCost == 0 {
		t.Fatalf("full preset is missing a feature: %+v", full)
	}
}
