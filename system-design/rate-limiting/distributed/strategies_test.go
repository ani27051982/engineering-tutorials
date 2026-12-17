// Unit tests for strategies.go: each approach across several nodes, and
// the anomalies the alternatives allow.
//
// Author: Animesh Kumar Dubey

package distributed

import (
	"testing"
	"time"

	ratelimit "tutorials/system-design/rate-limiting"
)

func nodes(n int, store Backend) []*Guard {
	gs := make([]*Guard, n)
	for i := range gs {
		gs[i] = &Guard{Backend: store, Net: fixedNet(300 * time.Microsecond), Timeout: 5 * time.Millisecond}
	}
	return gs
}

// Strong consistency for the counter: three nodes, one store, exactly the
// limit, and every decision pays one round trip.
func TestCentralCounterIsExactAcrossNodes(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	store := NewStore(clk)
	var strategies []Strategy
	for _, g := range nodes(3, store) {
		strategies = append(strategies, &CentralCounter{G: g, Limit: 10, Window: time.Second})
	}
	allowed := 0
	for i := 0; i < 30; i++ {
		r := strategies[i%3].Decide("k", clk.Now())
		if r.Latency != 300*time.Microsecond {
			t.Fatalf("latency %v", r.Latency)
		}
		if r.Decision.Allowed {
			allowed++
		}
	}
	if allowed != 10 || store.Ops() != 30 {
		t.Fatalf("allowed %d ops %d", allowed, store.Ops())
	}
}

// The anomaly the atomic script prevents: two nodes read 9, both decide
// "under 10", both write 10. Eleven requests got in and one increment is lost.
func TestReadThenWriteLosesAnUpdate(t *testing.T) {
	store := NewStore(ratelimit.NewFakeClock(t0))
	naive := NaiveCounter{Store: store, Limit: 10}
	for i := 0; i < 9; i++ {
		naive.Commit("k", naive.Read("k"))
	}
	a, b := naive.Read("k"), naive.Read("k") // both nodes read before either writes
	okA, okB := naive.Commit("k", a), naive.Commit("k", b)
	if !okA || !okB {
		t.Fatal("expected both racing nodes to admit")
	}
	if store.Get("k") != 10 {
		t.Fatalf("stored %d", store.Get("k"))
	}
	// 9 + 2 = 11 admitted against a limit of 10, and the counter says 10.
}

func TestCentralGCRADenyCacheIsExactAndSavesCalls(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	plainStore, cachedStore := NewStore(clk), NewStore(clk)
	plain := &CentralGCRA{G: &Guard{Backend: plainStore}, Policy: perSecond(5)}
	cached := &CentralGCRA{G: &Guard{Backend: cachedStore}, Policy: perSecond(5), CacheDenials: true}
	for i := 0; i < 200; i++ {
		clk.Advance(10 * time.Millisecond)
		a, b := plain.Decide("k", clk.Now()), cached.Decide("k", clk.Now())
		if a.Decision.Allowed != b.Decision.Allowed {
			t.Fatalf("step %d: plain %v, cached %v", i, a.Decision.Allowed, b.Decision.Allowed)
		}
	}
	if cachedStore.Ops() >= plainStore.Ops()/2 {
		t.Fatalf("deny cache made %d calls, plain %d", cachedStore.Ops(), plainStore.Ops())
	}
}

// Optimistic local buckets: between syncs every node spends the whole
// remaining budget, so 4 nodes admit 4x the burst; after a sync the fleet
// is in debt and the nodes hold back until it is repaid.
func TestLocalSyncOverAdmitsBetweenSyncsThenRepays(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	store := NewStore(clk)
	p := perSecond(10)
	var fleet []*LocalSync
	for _, g := range nodes(4, store) {
		fleet = append(fleet, &LocalSync{G: g, Policy: p, Interval: time.Second, Share: 1})
	}
	burst := 0
	for _, n := range fleet {
		for i := 0; i < 20; i++ {
			if n.Decide("k", clk.Now()).Decision.Allowed {
				burst++
			}
		}
	}
	if burst != 40 {
		t.Fatalf("before any sync the fleet admitted %d, want 4 x 10", burst)
	}
	if store.Ops() != 0 {
		t.Fatal("local decisions called the store")
	}
	// Two staggered sync rounds: in the first, each node learns about the
	// nodes that synced before it; after the second, every node sees the
	// whole fleet's debt.
	for round := 0; round < 2; round++ {
		clk.Advance(100 * time.Millisecond)
		for _, n := range fleet {
			n.Sync(clk.Now())
		}
	}
	for i, n := range fleet {
		if n.Decide("k", clk.Now()).Decision.Allowed {
			t.Fatalf("node %d admitted while the fleet is about 30 tokens in debt", i)
		}
	}
	clk.Advance(3 * time.Second) // 30 tokens of debt at 10/s
	allowed := 0
	for _, n := range fleet {
		if n.Decide("k", clk.Now()).Decision.Allowed {
			allowed++
		}
	}
	if allowed != 4 {
		t.Fatalf("after repaying, %d nodes admitted", allowed)
	}
}

func TestLocalSyncKeepsSpendWhenSyncFails(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	store := NewStore(clk)
	g := &Guard{Backend: store, Net: downNet{}, Timeout: time.Millisecond}
	n := &LocalSync{G: g, Policy: perSecond(10), Interval: time.Second, Share: 1}
	for i := 0; i < 6; i++ {
		n.Decide("k", clk.Now())
	}
	n.Sync(clk.Now()) // fails
	g.Net = Healthy{}
	n.Sync(clk.Now())
	if level, _ := store.SyncBucket(Cell{Key: "k", Policy: perSecond(10)}, 0, clk.Now(), nil); level != 400*time.Millisecond {
		t.Fatalf("store level %v, want 4 tokens left (6 spent survived the failed sync)", level)
	}
}

// A static split is exact only when traffic is even: all of a key's
// traffic on one of 4 nodes gets a quarter of the limit.
func TestLocalSplitUnderAdmitsSkewedTraffic(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	s := NewLocalSplit(perSecond(100), 4, clk)
	allowed := 0
	for i := 0; i < 1000; i++ {
		clk.Advance(time.Millisecond)
		if s.Decide("k", clk.Now()).Decision.Allowed {
			allowed++
		}
	}
	// One limiter would admit its burst of 100 plus 100 more in that second;
	// the node's quarter share admits 25 + 25.
	if allowed < 48 || allowed > 51 {
		t.Fatalf("allowed %d in 1 s on one node, want about 50 (a quarter of 200)", allowed)
	}
}

func TestHybridMovesHotKeysOffTheStore(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	store := NewStore(clk)
	g := &Guard{Backend: store}
	h := &Hybrid{Exact: &CentralGCRA{G: g, Policy: perSecond(1000)},
		Approx: &LocalSync{G: g, Policy: perSecond(1000), Interval: 100 * time.Millisecond, Share: 1}, HotAbove: 500}
	for i := 0; i < 2000; i++ { // 2,000 req/s for one second
		clk.Advance(500 * time.Microsecond)
		h.Decide("hot", clk.Now())
		if i%200 == 0 {
			h.Decide("cold", clk.Now())
		}
	}
	h.Decide("hot", clk.Now().Add(time.Millisecond)) // first request of the next second promotes it
	if !h.Hot("hot") || h.Hot("cold") {
		t.Fatalf("hot=%v cold=%v", h.Hot("hot"), h.Hot("cold"))
	}
	before := store.Ops()
	for i := 0; i < 1000; i++ {
		clk.Advance(500 * time.Microsecond)
		h.Decide("hot", clk.Now())
	}
	if store.Ops() != before {
		t.Fatal("hot key still calls the store on every request")
	}
	clk.Advance(2 * time.Second)
	for i := 0; i < 3; i++ {
		clk.Advance(time.Second)
		h.Decide("hot", clk.Now()) // one request a second: cools down
	}
	if h.Hot("hot") {
		t.Fatal("a key that went quiet stayed on the approximate path")
	}
}

// Clock skew with client timestamps: a node 700 ms ahead counts into the
// next window early, so the fleet admits two windows' worth in one second.
func TestClientTimestampsWithSkewOverAdmit(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0.Add(400 * time.Millisecond))
	run := func(clientTime bool) int {
		store := NewStore(clk)
		honest := &CentralCounter{G: &Guard{Backend: store}, Limit: 10, Window: time.Second, ClientTime: clientTime}
		ahead := &CentralCounter{G: &Guard{Backend: store}, Limit: 10, Window: time.Second, ClientTime: clientTime}
		allowed := 0
		for i := 0; i < 20; i++ {
			if honest.Decide("k", clk.Now()).Decision.Allowed {
				allowed++
			}
			if ahead.Decide("k", clk.Now().Add(700*time.Millisecond)).Decision.Allowed {
				allowed++
			}
		}
		return allowed
	}
	if got := run(false); got != 10 {
		t.Fatalf("store time: %d", got)
	}
	if got := run(true); got != 20 {
		t.Fatalf("client time: %d, want 20 (two windows at once)", got)
	}
}
