// Unit tests for dispatch (cost, Hungarian assignment, stacking), the menu
// cache, the rider index, the ETA model and admission control.
//
// Author: Animesh Kumar Dubey

package delivery

import (
	"context"
	"fmt"
	"math"
	"math/rand/v2"
	"sync"
	"testing"
	"time"
)

func bruteForce(cost [][]float64) float64 {
	n, m := len(cost), len(cost[0])
	best := math.Inf(1)
	used := make([]bool, m)
	var rec func(i int, sum float64)
	rec = func(i int, sum float64) {
		if i == n {
			best = math.Min(best, sum)
			return
		}
		assigned := false
		for j := 0; j < m; j++ {
			if !used[j] && !math.IsInf(cost[i][j], 1) {
				used[j] = true
				assigned = true
				rec(i+1, sum+cost[i][j])
				used[j] = false
			}
		}
		if !assigned || n > m {
			rec(i+1, sum) // row left unassigned (no free column)
		}
	}
	rec(0, 0)
	return best
}

func TestMinCostAssignmentMatchesBruteForce(t *testing.T) {
	rng := rand.New(rand.NewPCG(7, 7))
	for trial := 0; trial < 200; trial++ {
		n, m := 1+rng.IntN(5), 1+rng.IntN(5)
		if n > m {
			n, m = m, n // jobs <= riders: everyone can be served
		}
		cost := make([][]float64, n)
		for i := range cost {
			cost[i] = make([]float64, m)
			for j := range cost[i] {
				cost[i][j] = float64(rng.IntN(50))
			}
		}
		as := MinCostAssignment(cost)
		sum, seen := 0.0, map[int]bool{}
		for i, j := range as {
			if j < 0 || seen[j] {
				t.Fatalf("trial %d: row %d got column %d (%v)", trial, i, j, as)
			}
			seen[j] = true
			sum += cost[i][j]
		}
		if want := bruteForce(cost); math.Abs(sum-want) > 1e-9 {
			t.Fatalf("trial %d: cost %v, optimum %v", trial, sum, want)
		}
	}
}

func TestMinCostAssignmentMoreJobsThanRidersAndForbidden(t *testing.T) {
	inf := math.Inf(1)
	as := MinCostAssignment([][]float64{{5, inf}, {1, 2}, {inf, inf}})
	if as[2] != -1 || as[0] != 0 || as[1] != 1 {
		t.Fatalf("%v", as)
	}
}

func TestCostPenalisesIdleAndWaitingFood(t *testing.T) {
	d := DefaultDispatch()
	pick := koramangala
	near := FreeRider{ID: "r", Loc: Offset(pick, 1, 0)} // 3.9 min away
	ready := Epoch.Add(10 * time.Minute)
	c := d.Cost(near, Job{Pick: pick, ReadyAt: ready}, Epoch)
	if c.OK || c.IdleMin < 6 {
		t.Fatalf("a rider who would wait 6 min is not used yet: %+v", c)
	}
	c = d.Cost(near, Job{Pick: pick, ReadyAt: Epoch}, Epoch)
	if !c.OK || math.Abs(c.Cost-(c.TravelMin+2*c.FoodWaitMin)) > 1e-9 || c.FoodWaitMin == 0 {
		t.Fatalf("food waiting costs double: %+v", c)
	}
	if d.Cost(FreeRider{Loc: Offset(pick, 10, 0)}, Job{Pick: pick, ReadyAt: Epoch}, Epoch).OK {
		t.Fatal("beyond MaxPickupKm")
	}
	if !GreedyDispatch().Cost(near, Job{Pick: pick, ReadyAt: ready}, Epoch).OK {
		t.Fatal("greedy does not forbid idle riders")
	}
}

func TestStackPairsCloseOrdersOnly(t *testing.T) {
	d := DefaultDispatch()
	r := koramangala
	in := []JobInput{
		{OrderID: "a", Pick: r, Drop: Offset(r, 2, 0), ReadyAt: Epoch},
		{OrderID: "b", Pick: r, Drop: Offset(r, 2.3, 0.3), ReadyAt: Epoch.Add(2 * time.Minute)},
		{OrderID: "c", Pick: r, Drop: Offset(r, -2, 0), ReadyAt: Epoch},                        // other direction
		{OrderID: "d", Pick: Offset(r, 3, 0), Drop: Offset(r, 2, 0), ReadyAt: Epoch},           // other restaurant
		{OrderID: "e", Pick: r, Drop: Offset(r, 2, 0.1), ReadyAt: Epoch.Add(20 * time.Minute)}, // ready much later
	}
	jobs := d.Stack(in)
	if len(jobs) != 4 || jobs[0].ID != "a+b" || len(jobs[0].Orders) != 2 || !jobs[0].ReadyAt.Equal(Epoch.Add(2*time.Minute)) {
		t.Fatalf("%+v", jobs)
	}
	d.Stacking = false
	if len(d.Stack(in)) != 5 {
		t.Fatal("no stacking: one job per order")
	}
}

func TestMenuCacheTTLStaleAndCoalescing(t *testing.T) {
	c := NewMenuCache(CacheConfig{TTL: 10 * time.Second, StaleFor: 5 * time.Second, Coalesce: true, Shards: 4})
	_, out, fl, leader := c.Lookup("k", Epoch)
	if out != Miss || !leader {
		t.Fatal("cold miss leads the load")
	}
	if _, o, f2, l := c.Lookup("k", Epoch); o != Coalesced || l || f2 != fl {
		t.Fatal("a second reader waits for the same load")
	}
	c.Complete("k", []byte("v1"), nil, Epoch, fl)
	if v, o, _, _ := c.Lookup("k", Epoch.Add(9*time.Second)); o != Hit || string(v) != "v1" {
		t.Fatal("fresh hit")
	}
	v, o, f3, l := c.Lookup("k", Epoch.Add(12*time.Second))
	if o != StaleHit || !l || string(v) != "v1" {
		t.Fatal("stale is served while one reader refreshes")
	}
	if _, o, _, l := c.Lookup("k", Epoch.Add(12*time.Second)); o != StaleHit || l {
		t.Fatal("only one refresh at a time")
	}
	c.Complete("k", []byte("v2"), nil, Epoch.Add(12*time.Second), f3)
	if v, _, _, _ := c.Lookup("k", Epoch.Add(13*time.Second)); string(v) != "v2" {
		t.Fatal("refreshed")
	}
	if _, o, _, _ := c.Lookup("k", Epoch.Add(40*time.Second)); o != Miss {
		t.Fatal("too old to serve")
	}
	c2 := NewMenuCache(CacheConfig{TTL: time.Minute})
	c2.Complete("k", []byte("v"), nil, Epoch, nil)
	c2.Invalidate("k")
	if _, o, _, _ := c2.Lookup("k", Epoch); o != Miss {
		t.Fatal("invalidate")
	}
}

func TestHotKeysAndNearCache(t *testing.T) {
	c := NewMenuCache(DefaultCacheConfig())
	n := c.NewNode()
	for i := 0; i < 19; i++ {
		n.ReadNear("hot", Epoch)
	}
	n.Keep("hot", []byte("v"), Epoch)
	if _, ok := n.ReadNear("hot", Epoch); ok {
		t.Fatal("not hot yet at 19 reads, so nothing was kept")
	}
	n.Keep("hot", []byte("v"), Epoch) // 20 reads now
	if v, ok := n.ReadNear("hot", Epoch.Add(time.Second)); !ok || string(v) != "v" {
		t.Fatal("hot key answered from L1")
	}
	if hk := n.HotKeys(Epoch.Add(time.Second)); len(hk) != 1 || hk[0] != "hot" {
		t.Fatalf("hot keys %v", hk)
	}
	if _, ok := n.ReadNear("hot", Epoch.Add(3*time.Second)); ok {
		t.Fatal("L1 entries live NearTTL only")
	}
	if hk := n.HotKeys(Epoch.Add(10 * time.Second)); len(hk) != 0 {
		t.Fatal("hotness fades")
	}
}

func TestRiderIndexDropsStaleUpdatesAndFindsNearby(t *testing.T) {
	idx := NewRiderIndex(8)
	if !idx.Update("d1", koramangala, 5, Epoch) {
		t.Fatal("first update")
	}
	moved := Offset(koramangala, 1, 0)
	idx.Update("d1", moved, 6, Epoch.Add(5*time.Second))
	if idx.Update("d1", koramangala, 5, Epoch.Add(6*time.Second)) || idx.Stale != 1 {
		t.Fatal("a late update with an older sequence is dropped")
	}
	if p, _ := idx.Get("d1"); p.Loc != moved || p.Seq != 6 {
		t.Fatal("position is the newest")
	}
	idx.Update("d2", Offset(koramangala, 5, 0), 1, Epoch)
	near, shards := idx.Nearby(koramangala, 2)
	if len(near) != 1 || near[0].ID != "d1" || shards < 1 {
		t.Fatalf("nearby %v from %d shards", near, shards)
	}
	idx.Remove("d1")
	if _, ok := idx.Get("d1"); ok || idx.Count() != 1 {
		t.Fatal("removed")
	}
	idx.Clear()
	if idx.Update("d2", koramangala, 1, Epoch) || idx.Count() != 0 {
		t.Fatal("clear keeps sequence numbers, so an old update stays dropped")
	}
}

func TestRiderIndexRebalanceMovesHotCells(t *testing.T) {
	idx := NewRiderIndex(4)
	for i := 0; i < 400; i++ {
		p := Offset(koramangala, float64(i%4)*0.01, 0) // one hot spot: same block
		if i%4 == 3 {
			p = Offset(koramangala, 0, float64(i%40)*0.7)
		}
		idx.Update("d"+string(rune('a'+i%26))+string(rune('a'+i/26)), p, 1, Epoch)
	}
	before := idx.ShardLoad()
	moved := idx.Rebalance(8)
	if len(moved) == 0 {
		t.Fatalf("nothing moved, load %v", before)
	}
	for _, c := range moved {
		if idx.ShardFor(c) == hashShard(c, 4) {
			t.Fatalf("cell %s still on its default shard", c)
		}
	}
}

func hashShard(cell string, n int) int { return int(hash32(cell[:5]) % uint32(n)) }

func TestETAModelLearnsPrepAndBias(t *testing.T) {
	r := Restaurant{ID: "r", PrepMin: 15}
	m := NewETAModel(true)
	for i := 0; i < 20; i++ {
		m.ObservePrep(&r, 25)
	}
	if math.Abs(m.PrepEstimate(&r)-25) > 0.01 {
		t.Fatalf("prep estimate %v", m.PrepEstimate(&r))
	}
	if NewETAModel(false).PrepEstimate(&r) != 15 {
		t.Fatal("not learning: the declared time")
	}
	for i := 0; i < 400; i++ {
		m.ObserveDelivery(30, 34)
	}
	if math.Abs(m.Bias()-4) > 0.01 {
		t.Fatalf("bias %v, want 4 (an estimate that settles, not an integrator)", m.Bias())
	}
	c := NewCalibration(nil)
	c.Record(30, 33)
	c.Record(30, 27)
	c.Record(30, 40)
	s := c.Stats()
	if s.N != 3 || math.Abs(s.BiasMin-10.0/3) > 0.01 || math.Abs(s.Within5Pct-66.7) > 0.1 || math.Abs(s.LatePct-66.7) > 0.1 {
		t.Fatalf("%+v", s)
	}
}

func TestShedderSharesByClass(t *testing.T) {
	clock := NewManualClock(Epoch)
	s := NewShedder(10, true, clock)
	for i := 0; i < 5; i++ {
		if !s.Admit(Optional) {
			t.Fatal("optional fits under half the limit")
		}
	}
	if s.Admit(Optional) {
		t.Fatal("optional is shed at 50% of the limit")
	}
	for i := 0; i < 3; i++ {
		s.Admit(Normal)
	}
	// 8 in flight: normal is admitted below 8.5, critical below 10
	if !s.Admit(Normal) || s.Admit(Normal) || !s.Admit(Critical) || s.Admit(Critical) {
		t.Fatal("normal stops at 85%, critical at 100%")
	}
	if !s.Degraded() {
		t.Fatal("degraded right after shedding")
	}
	clock.Advance(11 * time.Second)
	if s.Degraded() {
		t.Fatal("degraded mode ends 10 s after the last shed")
	}
	s.Done()
	if s.InFlight() != 9 {
		t.Fatal("done releases")
	}
}

func TestTokenBucket(t *testing.T) {
	clock := NewManualClock(Epoch)
	tb := NewTokenBucket(0.5, 2, clock)
	a, _ := tb.Allow("c")
	b, _ := tb.Allow("c")
	c, wait := tb.Allow("c")
	if !a || !b || c || wait != 2*time.Second {
		t.Fatalf("burst of 2, then wait 2 s: %v %v %v %v", a, b, c, wait)
	}
	if ok, _ := tb.Allow("other"); !ok {
		t.Fatal("buckets are per key")
	}
	clock.Advance(2 * time.Second)
	if ok, _ := tb.Allow("c"); !ok {
		t.Fatal("refilled")
	}
}

// A ping that crosses a cell border takes the rider out of one shard and puts
// them into another. A read in between must not miss the rider: the engine
// would call them lost and cancel the order.
func TestRiderIsFoundWhileCrossingACellBorder(t *testing.T) {
	idx := NewRiderIndex(8)
	idx.Update("d1", koramangala, 1, Epoch)
	stop, done := make(chan struct{}), make(chan struct{})
	go func() {
		defer close(done)
		for seq := int64(2); ; seq++ {
			select {
			case <-stop:
				return
			default:
				idx.Update("d1", Offset(koramangala, float64(seq%2)*5, 0), seq, Epoch) // 5 km: another shard
			}
		}
	}()
	missed := 0
	for i := 0; i < 500000; i++ {
		if _, ok := idx.Get("d1"); !ok {
			missed++
		}
	}
	close(stop)
	<-done
	if missed > 0 {
		t.Fatalf("a rider who pings all the time was missed %d times", missed)
	}
}

func TestRemoveWhileCellsMoveLeavesNoGhost(t *testing.T) {
	for round := 0; round < 100; round++ {
		idx := NewRiderIndex(4)
		for i := 0; i < 200; i++ {
			idx.Update(fmt.Sprint("d", i), Offset(koramangala, float64(i%7)*0.6, 0), 1, Epoch)
		}
		var wg sync.WaitGroup
		wg.Add(2)
		go func() { defer wg.Done(); idx.Rebalance(16) }()
		go func() {
			defer wg.Done()
			for i := 0; i < 200; i++ {
				idx.Remove(fmt.Sprint("d", i))
			}
		}()
		wg.Wait()
		if n := idx.Count(); n != 0 {
			t.Fatalf("round %d: %d riders left after all were removed", round, n)
		}
	}
}

func TestRiderIndexKeepsNoEmptyCells(t *testing.T) {
	idx := NewRiderIndex(2)
	for i := 0; i < 500; i++ { // one phone reporting places all over the world
		idx.Update("d1", Point{Lat: float64(i%170) - 85, Lng: float64(i%350) - 175}, int64(i+1), Epoch)
	}
	cells := 0
	for _, s := range idx.shards {
		cells += len(s.cells)
	}
	if cells != 1 {
		t.Fatalf("one rider, %d cells kept", cells)
	}
}

func TestLoadThatPanicsReleasesItsReaders(t *testing.T) {
	c := NewMenuCache(DefaultCacheConfig())
	now := func() time.Time { return Epoch }
	if _, _, err := c.GetOrLoad(context.Background(), "k", now, func() ([]byte, error) { panic("database driver") }); err == nil {
		t.Fatal("the panic is an error")
	}
	if v, out, err := c.GetOrLoad(context.Background(), "k", now, func() ([]byte, error) { return []byte("menu"), nil }); err != nil || out != Miss || string(v) != "menu" {
		t.Fatalf("the next reader loads again: %q %s %v", v, out, err)
	}
}

func TestTokenBucketForgetsFullBuckets(t *testing.T) {
	clock := NewManualClock(Epoch)
	tb := NewTokenBucket(1, 5, clock)
	for i := 0; i < 1000; i++ {
		tb.Allow(fmt.Sprint("customer-", i))
	}
	clock.Advance(time.Minute)
	tb.Allow("one more")
	if len(tb.buckets) != 1 {
		t.Fatalf("%d buckets kept a minute later", len(tb.buckets))
	}
}
