// Unit tests for hierarchy.go: hierarchical quotas and fair sharing.
//
// Author: Animesh Kumar Dubey

package distributed

import (
	"math"
	"math/rand"
	"sort"
	"testing"
	"time"

	ratelimit "tutorials/system-design/rate-limiting"
)

func hierarchy(clk ratelimit.Clock, global GlobalLevel) *Hierarchy {
	return &Hierarchy{G: &Guard{Backend: NewCluster(4, clk)}, Global: global, Q: Quotas{
		Tenant: perSecond(6), User: perSecond(3), Endpoints: map[string]ratelimit.GCRAPolicy{"/search": perSecond(4)},
	}}
}

func TestHierarchyReportsTheLevelThatSaidNo(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	h := hierarchy(clk, nil)
	levels := map[string]int{}
	for _, req := range [][2]string{
		{"u1", "/a"}, {"u1", "/a"}, {"u1", "/a"}, {"u1", "/a"}, // user u1: burst 3
		{"u2", "/search"}, {"u3", "/search"}, {"u4", "/search"}, // tenant: 3 + these = 6
		{"u5", "/search"}, // tenant full
	} {
		r, level := h.Decide("acme", req[0], req[1], clk.Now())
		if r.Decision.Allowed {
			level = "allowed"
		}
		levels[level]++
	}
	if levels["allowed"] != 6 || levels[LevelUser] != 1 || levels[LevelTenant] != 1 {
		t.Fatalf("levels %v", levels)
	}
	clk.Advance(time.Second)
	for i := 0; i < 4; i++ {
		h.Decide("other", "u"+string(rune('a'+i)), "/search", clk.Now())
	}
	if _, level := h.Decide("other", "z", "/search", clk.Now()); level != LevelEndpoint {
		t.Fatalf("5th /search call refused by %q, want endpoint", level)
	}
}

func TestSplitGlobalShedsBeforeTheStore(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	h := hierarchy(clk, NewSplitGlobal(perSecond(8), 2)) // this node's share: 4
	cluster := h.G.Backend.(*Cluster)
	allowed := 0
	for i := 0; i < 10; i++ {
		r, level := h.Decide("t"+string(rune('a'+i)), "u", "/a", clk.Now())
		if r.Decision.Allowed {
			allowed++
		} else if level != LevelGlobal {
			t.Fatalf("rejected by %q", level)
		}
	}
	if allowed != 4 || cluster.Ops() != 4 {
		t.Fatalf("allowed %d, store calls %d: global rejections must not reach the store", allowed, cluster.Ops())
	}
}

func TestMaxMinFairWaterFilling(t *testing.T) {
	got := MaxMinFair(1000, map[string]float64{"noisy": 3000, "premium": 3000, "steady": 200, "small": 50},
		map[string]float64{"premium": 3})
	// steady (weight 1) asks for 200 but its share is 190: premium's weight
	// of 3 counts against everyone, not only against noisy.
	want := map[string]float64{"small": 50, "steady": 190, "noisy": 190, "premium": 570}
	for k, v := range want {
		if math.Abs(got[k]-v) > 1e-9 {
			t.Fatalf("%s: %v, want %v (all %v)", k, got[k], v, got)
		}
	}
	// Enough capacity for everyone: everyone gets their demand.
	if g := MaxMinFair(100, map[string]float64{"a": 10, "b": 20}, nil); g["a"] != 10 || g["b"] != 20 {
		t.Fatalf("under capacity: %v", g)
	}
}

func TestFairQuotaProtectsSmallTenantsFromANoisyOne(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	f := &FairQuota{Capacity: 100, Interval: time.Second}
	served := map[string]int{}
	for sec := 0; sec < 3; sec++ {
		for ms := 0; ms < 1000; ms++ {
			now := t0.Add(time.Duration(sec)*time.Second + time.Duration(ms)*time.Millisecond)
			clk.Advance(now.Sub(clk.Now()))
			for _, tenant := range []string{"noisy", "noisy", "noisy"} { // 3,000/s
				if d, done := f.Reserve(tenant, now); d.Allowed {
					done(true)
					if sec == 2 {
						served[tenant]++
					}
				}
			}
			if ms%50 == 0 { // 20/s
				if d, _ := f.Reserve("small", now); d.Allowed {
					if sec == 2 {
						served["small"]++
					}
				}
			}
		}
	}
	if served["small"] != 20 || served["noisy"] != 80 {
		t.Fatalf("third second: %v, want small 20 (all it asked) and noisy the other 80", served)
	}
	if a := f.Allocation(); a["small"] != 20 || a["noisy"] != 80 {
		t.Fatalf("allocation %v", a)
	}
}

// What one tenant takes from the spare capacity is gone for the others, and
// it never eats into an allocation.
func TestFairQuotaSharesTheSpareCapacityOnce(t *testing.T) {
	f := &FairQuota{Capacity: 10, Interval: time.Second}
	take := func(tenant string, now time.Time, n int) (got int) {
		for i := 0; i < n; i++ {
			if d, _ := f.Reserve(tenant, now); d.Allowed {
				got++
			}
		}
		return got
	}
	take("a", t0, 4)
	take("b", t0, 2)
	next := t0.Add(time.Second) // a has 4, b has 2, 4 are spare
	if got := take("a", next, 7); got != 7 {
		t.Fatalf("a got %d, want its 4 and 3 spare ones", got)
	}
	if got := take("new", next, 5); got != 1 {
		t.Fatalf("a new tenant got %d, want the 1 spare one that is left", got)
	}
	if got := take("b", next, 3); got != 2 {
		t.Fatalf("b got %d, want the 2 it was given", got)
	}
}

// Giving back a reservation restores exactly what it took, and nothing when
// the interval or the refill has already restored it.
func TestARefusedReservationGivesBackExactlyWhatItTook(t *testing.T) {
	for name, build := range map[string]func() GlobalLevel{
		"split": func() GlobalLevel { return NewSplitGlobal(perSecond(3), 1) },
		"fair":  func() GlobalLevel { return &FairQuota{Capacity: 3, Interval: time.Second} },
	} {
		left := func(g GlobalLevel, now time.Time) (n int) {
			for i := 0; i < 10; i++ {
				if d, done := g.Reserve("t", now); d.Allowed {
					done(true)
					n++
				}
			}
			return n
		}
		g := build()
		_, first := g.Reserve("t", t0)
		_, second := g.Reserve("t", t0)
		first(false)
		second(true)
		if n := left(g, t0); n != 2 {
			t.Errorf("%s: %d left after one reservation that passed and one that was refused, want 2", name, n)
		}
		if d, done := g.Reserve("t", t0); d.Allowed || done != nil {
			t.Errorf("%s: a refusal must hold nothing", name)
		}
		g = build()
		_, first = g.Reserve("t", t0)
		later := t0.Add(5 * time.Second)
		_, second = g.Reserve("t", later)
		second(true)
		first(false)
		if n := left(g, later); n != 2 {
			t.Errorf("%s: %d left after a late refusal, want 2: it must not add a request", name, n)
		}
	}
	// A reservation that came from the spare part goes back there.
	f := &FairQuota{Capacity: 2, Interval: time.Second}
	f.Reserve("a", t0)
	next := t0.Add(time.Second)
	_, done := f.Reserve("new", next)
	done(false)
	if d, _ := f.Reserve("newer", next); !d.Allowed {
		t.Error("the spare capacity was not given back")
	}
}

// Random histories of requests that overlap, pass and are refused: whatever
// passed must fit the limit on its own, checked with a plain GCRA.
func TestSplitGlobalNeverExceedsItsLimitWithRequestsInFlight(t *testing.T) {
	type inFlight struct {
		at   time.Time
		done func(bool)
	}
	for seed := int64(0); seed < 2000; seed++ {
		rng := rand.New(rand.NewSource(seed))
		policy := perSecond(1 + rng.Intn(5))
		g := NewSplitGlobal(policy, 1)
		now, waiting, passed := t0, []inFlight{}, []time.Time{}
		for i := 0; i < 60; i++ {
			now = now.Add(time.Duration(rng.Intn(400)) * time.Millisecond)
			if d, done := g.Reserve("t", now); d.Allowed {
				waiting = append(waiting, inFlight{now, done})
			}
			if len(waiting) > 0 && rng.Intn(3) > 0 {
				k, ok := rng.Intn(len(waiting)), rng.Intn(2) == 0
				waiting[k].done(ok)
				if ok {
					passed = append(passed, waiting[k].at)
				}
				waiting = append(waiting[:k], waiting[k+1:]...)
			}
		}
		sort.Slice(passed, func(i, j int) bool { return passed[i].Before(passed[j]) })
		var tat time.Time
		for i, at := range passed {
			var d ratelimit.Decision
			if tat, d = policy.Step(tat, at, 1); !d.Allowed {
				t.Fatalf("seed %d: request %d of %d is over the limit", seed, i, len(passed))
			}
		}
	}
}
