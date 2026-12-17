//go:build regression

// Named bug regressions for the distributed part of the lesson (store
// scripts, strategies, hierarchy and gateway). The load-test numbers are
// pinned by TestGoldenFiles through internal/scenarios.
//
// Author: Animesh Kumar Dubey
package regression

import (
	"net/http"
	"net/http/httptest"
	"strconv"
	"testing"
	"time"

	ratelimit "tutorials/system-design/rate-limiting"
	"tutorials/system-design/rate-limiting/distributed"
	"tutorials/system-design/rate-limiting/gateway"
)

// Bug: SyncBucket clamped an idle global bucket to "now" before charging
// the tokens a node spent since its last sync, ignoring the refill earned
// while they were spent. A single node at exactly the limit with a 1 s
// sync was told it was a full second in debt and admitted 550 of 1,000.
func TestRegression_SyncChargesSpendingWindowNotNow(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	store := distributed.NewStore(clk)
	cell := distributed.Cell{Key: "k", Policy: ratelimit.NewGCRAPolicy(10, 10)}
	clk.Advance(time.Second)
	level, _ := store.SyncBucket(cell, 10, t0, nil) // 10 spent during the last second at 10/s
	if level != time.Second {
		t.Fatalf("level %v, want a full bucket (1s = 10 tokens): the spend was paid for by the refill", level)
	}

	clk = ratelimit.NewFakeClock(t0)
	node := &distributed.LocalSync{G: &distributed.Guard{Backend: distributed.NewStore(clk)},
		Policy: ratelimit.NewGCRAPolicy(100, 10), Interval: time.Second, Share: 1}
	allowed := 0
	for i := 0; i < 1000; i++ { // exactly 100 req/s for 10 s
		clk.Advance(10 * time.Millisecond)
		if node.Decide("k", clk.Now()).Decision.Allowed {
			allowed++
		}
		if i%100 == 99 {
			node.Sync(clk.Now())
		}
	}
	if allowed != 1000 {
		t.Fatalf("a single node at exactly the limit admitted %d of 1000", allowed)
	}
}

// Bug: the levels were checked one by one, each consuming its token. A
// user hammering past its own limit kept spending the tenant's quota, so
// the tenant's other users were rejected although none of them was over.
func TestRegression_RejectedUserRequestDoesNotBurnTenantQuota(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	cfg := gateway.DefaultConfig(clk, distributed.FailClosed, nil)
	cfg.Global = nil
	g := gateway.New(cfg)
	code := func(user string) int {
		r := httptest.NewRequest(http.MethodGet, "/api/orders", nil)
		r.Header.Set("X-Tenant", "acme")
		r.Header.Set("X-User", user)
		w := httptest.NewRecorder()
		g.ServeHTTP(w, r)
		return w.Code
	}
	for i := 0; i < 500; i++ {
		code("noisy") // 10 allowed, 490 rejected by the user level
	}
	for i := 0; i < 40; i++ { // the tenant burst is 50: 40 left
		if c := code("quiet-" + strconv.Itoa(i)); c != 200 {
			t.Fatalf("quiet user %d got %d: the tenant quota was burned by rejected requests", i, c)
		}
	}
}

// Bug: the global level spent its token before the store said no, so a
// tenant over its own limit still drained the node's global capacity.
func TestRegression_GlobalLevelNotChargedWhenTenantRejects(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	h := &distributed.Hierarchy{
		G:      &distributed.Guard{Backend: distributed.NewStore(clk)},
		Q:      distributed.Quotas{Tenant: ratelimit.NewGCRAPolicy(1, 1), User: ratelimit.NewGCRAPolicy(100, 100)},
		Global: distributed.NewSplitGlobal(ratelimit.NewGCRAPolicy(5, 5), 1),
	}
	for i := 0; i < 50; i++ {
		h.Decide("greedy", "u", "/x", clk.Now()) // 1 allowed, 49 rejected by the tenant level
	}
	for i := 0; i < 4; i++ {
		if r, level := h.Decide("t"+strconv.Itoa(i), "u", "/x", clk.Now()); !r.Decision.Allowed {
			t.Fatalf("tenant %d rejected by %q: global capacity was spent on rejected requests", i, level)
		}
	}
}

// Bug: a tenant header of "}" emptied the hash tag, so the tenant, user and
// endpoint keys hashed to different slots, the script failed with
// CROSSSLOT, and a fail-open gateway admitted every request unlimited.
func TestRegression_BraceInTenantHeaderCannotForceCrossSlotFailOpen(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	cfg := gateway.DefaultConfig(clk, distributed.FailOpen, nil)
	cfg.Global = nil
	g := gateway.New(cfg)
	ok := 0
	for i := 0; i < 100; i++ {
		r := httptest.NewRequest(http.MethodGet, "/api/orders", nil)
		r.Header.Set("X-Tenant", "}")
		r.Header.Set("X-User", "u"+strconv.Itoa(i))
		w := httptest.NewRecorder()
		g.ServeHTTP(w, r)
		if w.Code == 200 {
			ok++
		}
	}
	if ok != 50 {
		t.Fatalf("%d of 100 admitted, want the tenant burst of 50", ok)
	}
}

// Bug: local-sync nodes synced only keys they had spent tokens on, so a
// node whose traffic paused never learned what the rest of the fleet spent
// and, when its traffic came back, admitted its whole stale local view.
func TestRegression_IdleNodeStillLearnsTheFleetsDebt(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	store := distributed.NewStore(clk)
	p := ratelimit.NewGCRAPolicy(10, 10)
	busy := &distributed.LocalSync{G: &distributed.Guard{Backend: store}, Policy: p, Interval: 100 * time.Millisecond, Share: 1}
	idle := &distributed.LocalSync{G: &distributed.Guard{Backend: store}, Policy: p, Interval: 100 * time.Millisecond, Share: 1}
	idle.Decide("k", clk.Now()) // the idle node has seen the key once
	for i := 0; i < 9; i++ {
		busy.Decide("k", clk.Now())
	}
	clk.Advance(100 * time.Millisecond)
	busy.Sync(clk.Now())
	idle.Sync(clk.Now()) // spent 1 here, now learns the fleet spent 10
	clk.Advance(100 * time.Millisecond)
	idle.Sync(clk.Now()) // nothing spent since: must still sync
	allowed := 0
	for i := 0; i < 10; i++ {
		if idle.Decide("k", clk.Now()).Decision.Allowed {
			allowed++
		}
	}
	if allowed > 2 { // 200 ms of refill at 10/s
		t.Fatalf("idle node admitted %d from a stale view", allowed)
	}
}
