// Unit tests for engine.go: the mode presets, TTL jitter, the XFetch test,
// and every path of the per-instance state machine (hit, miss, join,
// stale, early recompute, lease granted, busy, poll, fail open, late grant,
// rejected write, failure, a waiter leaving).
//
// Author: Animesh Kumar Dubey

package stampede

import (
	"errors"
	"math"
	"math/rand/v2"
	"sync"
	"testing"
	"time"
)

func at(d time.Duration) time.Time { return Epoch.Add(d) }

func seeded(t *testing.T, mode string) (*Instance, *Policy) {
	t.Helper()
	p := MustPolicy(mode, 10*time.Second)
	p.Jitter = 0
	in := NewInstance("app-0", NewStore(1), 1)
	in.Seed(&p, "k", "v1", 1, 200*time.Millisecond, Epoch)
	return in, &p
}

func TestPresets(t *testing.T) {
	for _, m := range Modes {
		p, err := NewPolicy(m, time.Second)
		if err != nil || p.Name != m || p.TTL != time.Second {
			t.Fatal(m, err)
		}
	}
	all := MustPolicy(ModeAll, time.Second)
	if !all.SingleFlight || !all.Lease || !all.StaleWhileRevalidate || !all.XFetch || all.Jitter == 0 {
		t.Fatalf("all: %+v", all)
	}
	if _, err := NewPolicy("bogus", time.Second); err == nil {
		t.Fatal("unknown mode accepted")
	}
}

func TestJitteredTTLStaysWithinBounds(t *testing.T) {
	rng := rand.New(rand.NewPCG(1, 2))
	for i := 0; i < 10000; i++ {
		d := JitteredTTL(time.Minute, 0.2, rng.Float64())
		if d > time.Minute || d < 48*time.Second {
			t.Fatalf("ttl %v outside [48 s, 60 s]", d)
		}
	}
	if JitteredTTL(time.Minute, 0, 0.9) != time.Minute || JitteredTTL(time.Minute, 5, 0.5) != 30*time.Second {
		t.Fatal("jitter 0 or above 1")
	}
}

func TestXFetchProbabilityMatchesTheFormula(t *testing.T) {
	e := Entry{FreshUntil: at(10 * time.Second), Delta: 200 * time.Millisecond}
	rng := rand.New(rand.NewPCG(3, 4))
	for _, c := range []struct {
		left time.Duration
		beta float64
	}{{200 * time.Millisecond, 1}, {500 * time.Millisecond, 2}, {100 * time.Millisecond, 0.5}} {
		hits := 0
		const n = 40000
		for i := 0; i < n; i++ {
			if XFetchEarly(e, e.FreshUntil.Add(-c.left), c.beta, 1-rng.Float64()) {
				hits++
			}
		}
		want := math.Exp(-c.left.Seconds() / (0.2 * c.beta))
		if got := float64(hits) / n; math.Abs(got-want) > 0.01 {
			t.Errorf("left %v beta %v: %.3f, want %.3f", c.left, c.beta, got, want)
		}
	}
	if XFetchEarly(Entry{FreshUntil: at(time.Second)}, Epoch, 1, 0.0001) {
		t.Fatal("delta 0 must never recompute early")
	}
	if !XFetchEarly(e, at(9*time.Second), 1, 0) {
		t.Fatal("r = 0 is the largest possible gap and must recompute")
	}
}

func TestHitMissAndExpired(t *testing.T) {
	in, p := seeded(t, ModeNone)
	if d := in.Lookup(p, "k", at(time.Second)); d.Action != ActHit || d.Entry.Value != "v1" {
		t.Fatalf("%v", d.Action)
	}
	d := in.Lookup(p, "k", at(11*time.Second))
	if d.Action != ActLoad || d.Flight.Reason != "miss" { // hard TTL = soft TTL without SWR: gone
		t.Fatalf("%v %s", d.Action, d.Flight.Reason)
	}
	if d2 := in.Lookup(p, "k", at(11*time.Second)); d2.Action != ActLoad || d2.Flight == d.Flight {
		t.Fatal("without singleflight every request loads")
	}
}

func TestSingleFlightJoinsAndFinishWakesWaiters(t *testing.T) {
	in, p := seeded(t, ModeSingleFlight)
	lead := in.Lookup(p, "k", at(11*time.Second))
	j1 := in.Lookup(p, "k", at(11*time.Second))
	j2 := in.Lookup(p, "k", at(11*time.Second))
	if lead.Action != ActLoad || j1.Action != ActJoin || j2.Flight != lead.Flight || in.Waiting() != 2 || in.Flights() != 1 {
		t.Fatalf("lead %v join %v waiting %d", lead.Action, j1.Action, in.Waiting())
	}
	res := in.Finish(lead.Flight, "v2", 2, at(11200*time.Millisecond))
	<-j1.Flight.Done()
	e, err := j1.Flight.Result()
	if err != nil || e.Value != "v2" || res.Write != Stored || res.Cost != 200*time.Millisecond {
		t.Fatalf("%+v %v %+v", e, err, res)
	}
	if in.Waiting() != 0 || in.Flights() != 0 {
		t.Fatal("flight not cleaned up")
	}
	if d := in.Lookup(p, "k", at(12*time.Second)); d.Action != ActHit || d.Entry.Delta != 200*time.Millisecond {
		t.Fatal("the new value should be cached with its recompute time")
	}
}

func TestStaleWhileRevalidateServesStaleAndRefreshesOnce(t *testing.T) {
	in, p := seeded(t, ModeStale)
	d := in.Lookup(p, "k", at(12*time.Second))
	if d.Action != ActStale || d.Refresh == nil || d.Next != ActLoad || !d.Refresh.Background || d.Refresh.Reason != "stale" {
		t.Fatalf("%+v", d)
	}
	d2 := in.Lookup(p, "k", at(12*time.Second))
	if d2.Action != ActStale || d2.Refresh != nil {
		t.Fatal("second stale request started another refresh")
	}
	in.Finish(d.Refresh, "v2", 2, at(12200*time.Millisecond))
	if d3 := in.Lookup(p, "k", at(12300*time.Millisecond)); d3.Action != ActHit || d3.Entry.Value != "v2" {
		t.Fatal("refresh result not served")
	}
	// Past the hard TTL (soft 22.2 s + 10 s) it is a plain miss.
	if d4 := in.Lookup(p, "k", at(33*time.Second)); d4.Action != ActLoad || d4.Flight.Reason != "miss" {
		t.Fatalf("%v", d4.Action)
	}
}

func TestMissDuringBackgroundRefreshJoinsIt(t *testing.T) {
	in, p := seeded(t, ModeStale)
	d := in.Lookup(p, "k", at(12*time.Second))
	// Another key path: the entry vanishes (flush) while the refresh runs.
	in.Store().Flush()
	j := in.Lookup(p, "k", at(12*time.Second))
	if j.Action != ActJoin || j.Flight != d.Refresh {
		t.Fatalf("%v", j.Action)
	}
}

func TestXFetchRecomputesEarlyInForegroundOrBackground(t *testing.T) {
	in, p := seeded(t, ModeXFetch)
	p.Beta = 1e6 // always early
	d := in.Lookup(p, "k", at(time.Second))
	if d.Action != ActLoad || d.Flight.Reason != "early" {
		t.Fatalf("xfetch: %v", d.Action)
	}
	in2, p2 := seeded(t, ModeAll)
	p2.Beta = 1e6
	d2 := in2.Lookup(p2, "k", at(time.Second))
	if d2.Action != ActHit || d2.Refresh == nil || d2.Next != ActLease || d2.Refresh.Reason != "early" {
		t.Fatalf("all: %v", d2.Action)
	}
	if d3 := in2.Lookup(p2, "k", at(time.Second)); d3.Refresh != nil {
		t.Fatal("a second early refresh started while one runs")
	}
}

func TestLeaseGrantedBusyPollAndValueFound(t *testing.T) {
	store := NewStore(1)
	leases := NewLeaseService()
	p := MustPolicy(ModeLease, 10*time.Second)
	a, b := NewInstance("app-0", store, 1), NewInstance("app-1", store, 2)
	da := a.Lookup(&p, "k", Epoch)
	db := b.Lookup(&p, "k", Epoch)
	if da.Action != ActLease || db.Action != ActLease {
		t.Fatal("both instances must ask for the lease")
	}
	if d := a.OnLeaseReply(da.Flight, leases.Acquire("k", a.ID, p.LeaseTTL, Epoch), Epoch); d.Action != ActLoad || da.Flight.Token == 0 {
		t.Fatal("granted lease must load")
	}
	if d := b.OnLeaseReply(db.Flight, leases.Acquire("k", b.ID, p.LeaseTTL, Epoch), Epoch); d.Action != ActRetry || !db.Flight.Polled {
		t.Fatal("busy lease must poll")
	}
	if d := b.Retry(db.Flight, at(20*time.Millisecond)); d.Action != ActLease {
		t.Fatal("nothing cached yet: ask again")
	}
	b.OnLeaseReply(db.Flight, leases.Acquire("k", b.ID, p.LeaseTTL, at(20*time.Millisecond)), at(20*time.Millisecond))
	a.Finish(da.Flight, "v1", 1, at(200*time.Millisecond))
	d := b.Retry(db.Flight, at(220*time.Millisecond))
	if d.Action != ActHit || d.Entry.Value != "v1" || db.Flight.Loaded {
		t.Fatalf("poller should find the holder's value: %v", d.Action)
	}
	if b.Flights() != 0 {
		t.Fatal("poller's flight not closed")
	}
}

func TestLeaseWaitExhaustedFailsOpen(t *testing.T) {
	store := NewStore(1)
	p := MustPolicy(ModeLease, 10*time.Second)
	in := NewInstance("app-1", store, 1)
	d := in.Lookup(&p, "k", Epoch)
	in.OnLeaseReply(d.Flight, LeaseReply{Holder: "app-0"}, Epoch)
	r := in.Retry(d.Flight, Epoch.Add(p.LeaseMaxWait))
	if r.Action != ActLoad || !d.Flight.FailOpen {
		t.Fatalf("%v", r.Action)
	}
}

func TestLockTimeoutFailsOpenAndLateGrantIsReleased(t *testing.T) {
	in := NewInstance("app-0", NewStore(1), 1)
	p := MustPolicy(ModeLease, 10*time.Second)
	d := in.Lookup(&p, "k", Epoch)
	if r := in.OnLeaseTimeout(d.Flight, at(50*time.Millisecond)); r.Action != ActLoad || !d.Flight.FailOpen {
		t.Fatal("timeout must load without a lease")
	}
	late := in.OnLeaseReply(d.Flight, LeaseReply{Granted: true, Token: 9}, at(250*time.Millisecond))
	if late.Action != ActRelease || late.Token != 9 {
		t.Fatalf("late grant: %v", late.Action)
	}
	if in.OnLeaseReply(d.Flight, LeaseReply{}, at(250*time.Millisecond)).Action != ActNone {
		t.Fatal("a late busy answer needs nothing")
	}
	if in.OnLeaseTimeout(d.Flight, at(300*time.Millisecond)).Action != ActNone {
		t.Fatal("a second timeout must be ignored")
	}
}

func TestRejectedWriteGivesWaitersTheNewerValue(t *testing.T) {
	store := NewStore(1)
	p := MustPolicy(ModeSingleFlight, 10*time.Second)
	in := NewInstance("app-0", store, 1)
	d := in.Lookup(&p, "k", Epoch)
	j := in.Lookup(&p, "k", Epoch)
	store.Put("k", Entry{Value: "v3", Version: 3, FreshUntil: at(time.Minute)})
	res := in.Finish(d.Flight, "v2", 2, at(200*time.Millisecond))
	e, _ := j.Flight.Result()
	if res.Write != OlderVersion || e.Value != "v3" {
		t.Fatalf("write %s, waiters got %s", res.Write, e.Value)
	}
}

func TestFailEndsFlightWithErrorAndNextRequestRetries(t *testing.T) {
	in, p := seeded(t, ModeSingleFlight)
	d := in.Lookup(p, "k", at(11*time.Second))
	j := in.Lookup(p, "k", at(11*time.Second))
	boom := errors.New("boom")
	in.Fail(d.Flight, boom)
	if _, err := j.Flight.Result(); !errors.Is(err, boom) {
		t.Fatal(err)
	}
	if n := in.Lookup(p, "k", at(11*time.Second)); n.Action != ActLoad {
		t.Fatal("after a failure the next request must lead a new flight")
	}
	if tok := in.Fail(n2(in, p), nil); tok != 0 {
		t.Fatal("no lease, no token")
	}
}

func n2(in *Instance, p *Policy) *Flight { return in.Lookup(p, "other", Epoch).Flight }

func TestLeaveDropsAWaiter(t *testing.T) {
	in, p := seeded(t, ModeSingleFlight)
	d := in.Lookup(p, "k", at(11*time.Second))
	j := in.Lookup(p, "k", at(11*time.Second))
	in.Leave(j.Flight)
	if in.Waiting() != 0 || d.Flight.Waiters() != 0 {
		t.Fatal("waiter not removed")
	}
	in.Finish(d.Flight, "v2", 2, at(11200*time.Millisecond))
	in.Leave(j.Flight) // after the end: no effect
	if in.Waiting() != 0 {
		t.Fatal("negative waiters")
	}
}

func TestStartRefreshOnlyOncePerKey(t *testing.T) {
	in, p := seeded(t, ModeLease)
	d := in.StartRefresh(p, "k", "refresh_ahead", Epoch)
	if d.Action != ActLease || !d.Flight.Background {
		t.Fatal(d.Action)
	}
	if in.StartRefresh(p, "k", "refresh_ahead", Epoch).Flight != nil {
		t.Fatal("second refresh of the same key")
	}
}

func TestConcurrentLookupsLoadOncePerInstance(t *testing.T) {
	store := NewStore(2)
	p := MustPolicy(ModeSingleFlight, time.Minute)
	in := NewInstance("app-0", store, 1)
	var wg sync.WaitGroup
	var mu sync.Mutex
	loads := 0
	for i := 0; i < 64; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			d := in.Lookup(&p, "k", Epoch)
			switch d.Action {
			case ActLoad:
				mu.Lock()
				loads++
				mu.Unlock()
				in.Finish(d.Flight, "v1", 1, Epoch)
			case ActJoin:
				<-d.Flight.Done()
			}
		}()
	}
	wg.Wait()
	if loads != 1 || in.Waiting() != 0 || in.Flights() != 0 {
		t.Fatalf("loads %d waiting %d flights %d", loads, in.Waiting(), in.Flights())
	}
}

// An early refresh starts while the value is still fresh. The value that it
// means to replace must not stop it after the lease is granted.
func TestGrantedLeaseStillReplacesAValueThatWasFreshBefore(t *testing.T) {
	store, leases := NewStore(1), NewLeaseService()
	p := MustPolicy(ModeLease, 10*time.Second)
	in := NewInstance("app-0", store, 1)
	in.Seed(&p, "k", "v1", 1, time.Millisecond, Epoch)
	d := in.StartRefresh(&p, "k", "refresh_ahead", at(time.Second))
	if d.Action != ActLease {
		t.Fatalf("refresh starts with %v", d.Action)
	}
	r := in.OnLeaseReply(d.Flight, leases.Acquire("k", in.ID, p.LeaseTTL, at(time.Second)), at(time.Second))
	if r.Action != ActLoad {
		t.Fatalf("after the grant: %v, want a load", r.Action)
	}
}
