// Unit tests for hierarchy.go: hierarchical quotas and fair sharing.
//
// Author: Animesh Kumar Dubey

package distributed

import (
	"math"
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
				if f.Peek(tenant, now).Allowed {
					f.Commit(tenant, now)
					if sec == 2 {
						served[tenant]++
					}
				}
			}
			if ms%50 == 0 { // 20/s
				if f.Peek("small", now).Allowed {
					f.Commit("small", now)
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
