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

// blockingBackend holds every GCRA call until gate is closed, like requests
// that are all waiting for the store at the same time.
type blockingBackend struct {
	distributed.Backend
	arrived chan struct{}
	gate    chan struct{}
}

func (b blockingBackend) GCRA(cells []distributed.Cell, cost int, now *time.Time) (ratelimit.Decision, int, error) {
	b.arrived <- struct{}{}
	<-b.gate
	return b.Backend.GCRA(cells, cost, now)
}

// Bug: the global level was looked at before the store call and charged after
// it. All requests that were waiting for the store together passed the same
// look: 40 of 40 with a global capacity of 5.
func TestRegression_GlobalLevelHoldsForRequestsInFlight(t *testing.T) {
	big := ratelimit.NewGCRAPolicy(1000, 1000)
	for name, global := range map[string]distributed.GlobalLevel{
		"fair quota":   &distributed.FairQuota{Capacity: 5, Interval: time.Second},
		"static split": distributed.NewSplitGlobal(ratelimit.NewGCRAPolicy(5, 5), 1),
	} {
		clk := ratelimit.NewFakeClock(t0)
		const n = 40
		store := blockingBackend{distributed.NewStore(clk), make(chan struct{}, n), make(chan struct{})}
		h := &distributed.Hierarchy{G: &distributed.Guard{Backend: store}, Q: distributed.Quotas{Tenant: big, User: big}, Global: global}
		results := make(chan bool, n)
		for i := 0; i < n; i++ {
			go func() {
				r, _ := h.Decide("acme", "u", "/x", clk.Now())
				results <- r.Decision.Allowed
			}()
		}
		// Every request is either at the store or refused before the store answers.
		waiting, refused := 0, 0
		for waiting+refused < n {
			select {
			case <-store.arrived:
				waiting++
			case <-results:
				refused++
			}
		}
		close(store.gate)
		allowed := 0
		for i := 0; i < waiting; i++ {
			if <-results {
				allowed++
			}
		}
		if allowed != 5 {
			t.Errorf("%s: %d of %d admitted, want the global 5", name, allowed, n)
		}
	}
}

// Bug: FairQuota held every known tenant to what it had asked for one second
// earlier, also when most of the capacity was idle. One request in one second
// meant one request in the next: a user of a quiet gateway got 429 from the
// global level with 199 of 200 requests per second free.
func TestRegression_FairQuotaDoesNotRefuseWhileCapacityIsIdle(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	g := gateway.New(gateway.DefaultConfig(clk, distributed.FailClosed, nil))
	code := func(user string) int {
		r := httptest.NewRequest(http.MethodGet, "/api/orders", nil)
		r.Header.Set("X-Tenant", "acme")
		r.Header.Set("X-User", user)
		w := httptest.NewRecorder()
		g.ServeHTTP(w, r)
		return w.Code
	}
	code("u0")
	clk.Advance(time.Second)
	for i := 1; i <= 40; i++ {
		if c := code("u" + strconv.Itoa(i)); c != 200 {
			t.Fatalf("request %d of the second second: %d", i, c)
		}
	}
}

// Bug: a node charged a burst from the time of its last sync. For a key that
// had been quiet for a while that was long ago, so the store counted a refill
// that a full bucket never gets, and the burst cost the fleet nothing.
func TestRegression_SyncAfterAQuietSpellChargesTheBurst(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	store := distributed.NewStore(clk)
	p := ratelimit.NewGCRAPolicy(10, 10)
	node := &distributed.LocalSync{G: &distributed.Guard{Backend: store}, Policy: p, Interval: 100 * time.Millisecond, Share: 1}
	node.Decide("k", clk.Now())
	node.Sync(clk.Now())
	clk.Advance(1100 * time.Millisecond) // still active: not dropped, but not synced meanwhile either
	allowed := 0
	burst := func() {
		for i := 0; i < 20; i++ {
			if node.Decide("k", clk.Now()).Decision.Allowed {
				allowed++
			}
		}
	}
	burst()
	node.Sync(clk.Now())
	burst()
	if allowed != 10 {
		t.Fatalf("%d admitted in one instant with a burst of 10", allowed)
	}
	// The other nodes must see it in the store: nothing is left for them.
	if d, _, _ := store.GCRA([]distributed.Cell{{Key: "k", Policy: p}}, 1, nil); d.Allowed {
		t.Fatal("the store still has room after a whole burst was spent")
	}
}

// Bug: the store charges all spending of an interval from its first token. A
// key that was used once, stayed idle until its bucket was full, and then
// spent a burst before the next sync got refill counted that the full bucket
// had wasted. One node on its own, with nobody to miss, went 9 over its limit.
func TestRegression_ASyncNeverRaisesTheCreditOfALoneNode(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	node := &distributed.LocalSync{G: &distributed.Guard{Backend: distributed.NewStore(clk)},
		Policy: ratelimit.NewGCRAPolicy(10, 10), Interval: time.Second, Share: 1}
	spend := func(n int) (allowed int) {
		for i := 0; i < n; i++ {
			if node.Decide("k", clk.Now()).Decision.Allowed {
				allowed++
			}
		}
		return allowed
	}
	spend(1)
	clk.Advance(time.Second)
	allowed := spend(20)
	node.Sync(clk.Now())
	allowed += spend(20)
	if allowed != 10 {
		t.Fatalf("%d admitted in one instant with a burst of 10", allowed)
	}
}

// Bug: when a sync answered, the node took over the store's level as its
// credit and forgot what it had admitted while the call was on its way.
func TestRegression_RequestsDecidedDuringASyncAreNotFree(t *testing.T) {
	// The fleet's burst is 20 in the second case, of which this node takes at
	// most half of what is left at a time.
	for _, c := range []struct {
		share        float64
		burst, least int
	}{{1, 10, 10}, {0.5, 20, 10}} {
		clk := ratelimit.NewFakeClock(t0)
		allowed := 0
		var node *distributed.LocalSync
		decide := func() {
			for i := 0; i < 5; i++ {
				if node.Decide("k", clk.Now()).Decision.Allowed {
					allowed++
				}
			}
		}
		store := syncHook{distributed.NewStore(clk), decide}
		node = &distributed.LocalSync{G: &distributed.Guard{Backend: store}, Policy: ratelimit.NewGCRAPolicy(10, c.burst),
			Interval: time.Second, Share: c.share}
		decide()
		for i := 0; i < 10; i++ {
			node.Sync(clk.Now())
		}
		if allowed < c.least || allowed > c.burst {
			t.Fatalf("share %v: one node admitted %d in one instant, the fleet's burst is %d", c.share, allowed, c.burst)
		}
	}
}

// syncHook runs during after the store has answered a sync and before the
// node sees the answer.
type syncHook struct {
	distributed.Backend
	during func()
}

func (s syncHook) SyncBucket(c distributed.Cell, used int, since time.Time, now *time.Time) (time.Duration, error) {
	level, err := s.Backend.SyncBucket(c, used, since, now)
	s.during()
	return level, err
}
