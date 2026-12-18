// Unit tests for the hash ring, bounded loads and the hashing helpers.
//
// Author: Animesh Kumar Dubey
package sticky

import (
	"fmt"
	"math"
	"testing"
)

func TestHash64IsStableAndSpreads(t *testing.T) {
	if Hash64("user-1") != Hash64("user-1") {
		t.Fatal("hash is not deterministic")
	}
	buckets := make([]float64, 4)
	for i := 0; i < 40000; i++ {
		buckets[Hash64(fmt.Sprintf("s-%d", i))%4]++
	}
	if s := Spread(buckets); s.MaxOverAvg > 1.03 {
		t.Fatalf("mod 4 buckets too uneven: %+v %v", s, buckets)
	}
}

func TestRingWalkVisitsEveryNodeOnceStartingAtOwner(t *testing.T) {
	r := NewRing([]string{"b1", "b2", "b3", "b4"}, DefaultVNodes)
	for i := 0; i < 200; i++ {
		key := fmt.Sprintf("k%d", i)
		w := r.Walk(key)
		if len(w) != 4 || w[0] != r.Owner(key) {
			t.Fatalf("walk %v owner %s", w, r.Owner(key))
		}
		seen := map[string]bool{}
		for _, n := range w {
			if seen[n] {
				t.Fatalf("walk %v repeats %s", w, n)
			}
			seen[n] = true
		}
	}
}

func TestRingSharesAreNearEqualWith160Points(t *testing.T) {
	r := NewRing([]string{"b1", "b2", "b3", "b4", "b5"}, DefaultVNodes)
	total := 0.0
	for n, s := range r.Shares() {
		total += s
		if s < 0.15 || s > 0.25 {
			t.Errorf("%s owns %.3f of the ring, want about 0.2", n, s)
		}
	}
	if math.Abs(total-1) > 1e-9 {
		t.Fatalf("shares add up to %v", total)
	}
}

// Adding a fifth node moves only the keys the new node takes (about 1/5),
// and nothing moves between the old nodes. Modulo hashing moves about 4/5.
func TestAddingANodeMovesOnlyItsShare(t *testing.T) {
	before := NewRing([]string{"b1", "b2", "b3", "b4"}, DefaultVNodes)
	after := NewRing([]string{"b1", "b2", "b3", "b4", "b5"}, DefaultVNodes)
	old4, new5 := []string{"b1", "b2", "b3", "b4"}, []string{"b1", "b2", "b3", "b4", "b5"}
	const n = 20000
	ringMoved, modMoved := 0, 0
	for i := 0; i < n; i++ {
		key := fmt.Sprintf("s-%d", i)
		a, b := before.Owner(key), after.Owner(key)
		if a != b {
			ringMoved++
			if b != "b5" {
				t.Fatalf("%s moved from %s to %s, not to the new node", key, a, b)
			}
		}
		h := Hash64(key)
		if moduloWalk(old4, h)[0] != moduloWalk(new5, h)[0] {
			modMoved++
		}
	}
	if f := float64(ringMoved) / n; f < 0.15 || f > 0.25 {
		t.Errorf("ring moved %.3f, want about 0.2", f)
	}
	if f := float64(modMoved) / n; f < 0.77 || f > 0.83 {
		t.Errorf("mod N moved %.3f, want about 0.8", f)
	}
}

func TestBoundedCap(t *testing.T) {
	cases := []struct {
		c            float64
		total, nodes int
		want         int
	}{
		{1.25, 0, 4, 1},       // ceil(1.25 * 1 / 4)
		{1.25, 99, 4, 32},     // ceil(1.25 * 100 / 4) = 31.25 -> 32
		{1.0, 7, 4, 2},        // ceil(8 / 4)
		{2.0, 9999, 5, 4000},  // ceil(2 * 10000 / 5)
		{1.25, 10, 0, 0},      // no nodes
		{1.1, 9999, 5, 2200},  // the bounded-loads example
		{1.5, 9999, 5, 3000},  // ditto
		{1.25, 9999, 5, 2500}, // ditto
	}
	for _, c := range cases {
		if got := BoundedCap(c.c, c.total, c.nodes); got != c.want {
			t.Errorf("BoundedCap(%v, %d, %d) = %d, want %d", c.c, c.total, c.nodes, got, c.want)
		}
	}
}

// The defining property: placing keys one by one with BoundedPick never
// puts more than the cap on any node, whatever the key mix.
func TestBoundedPickNeverExceedsTheCap(t *testing.T) {
	r := NewRing([]string{"b1", "b2", "b3", "b4", "b5"}, DefaultVNodes)
	load := map[string]int{}
	all := func(string) bool { return true }
	get := func(n string) int { return load[n] }
	total := 0
	for i := 0; i < 5000; i++ {
		key := "hot" // the worst case: every request has the same key
		if i%3 == 0 {
			key = fmt.Sprintf("k%d", i)
		}
		n, _ := BoundedPick(r.Walk(key), all, get, 1.25)
		if load[n]+1 > BoundedCap(1.25, total, 5) {
			t.Fatalf("request %d: %s at %d passes cap %d", i, n, load[n]+1, BoundedCap(1.25, total, 5))
		}
		load[n]++
		total++
	}
	vals := []float64{}
	for _, n := range []string{"b1", "b2", "b3", "b4", "b5"} {
		vals = append(vals, float64(load[n]))
	}
	if s := Spread(vals); s.MaxOverAvg > 1.25 {
		t.Fatalf("max/avg %v passes the bound", s.MaxOverAvg)
	}
}

func TestBoundedPickSkipsFilteredAndReportsSkips(t *testing.T) {
	walk := []string{"b1", "b2", "b3"}
	load := map[string]int{"b1": 10, "b2": 0, "b3": 0}
	n, skipped := BoundedPick(walk, func(n string) bool { return true }, func(n string) int { return load[n] }, 1.25)
	if n != "b2" || skipped != 1 {
		t.Fatalf("got %s skipped %d, want b2 skipped 1", n, skipped)
	}
	n, _ = BoundedPick(walk, func(n string) bool { return n != "b2" }, func(n string) int { return load[n] }, 1.25)
	if n != "b3" {
		t.Fatalf("got %s, want b3 (b2 filtered out)", n)
	}
	if n, _ := BoundedPick(walk, func(string) bool { return false }, func(string) int { return 0 }, 1.25); n != "" {
		t.Fatalf("no candidates should give no node, got %s", n)
	}
}

func TestZipfDrawsFavourLowRanks(t *testing.T) {
	z := NewZipf(1000, 1.0)
	r := NewRand(7)
	counts := make([]int, 1000)
	for i := 0; i < 100000; i++ {
		counts[z.Draw(r)]++
	}
	if counts[0] < counts[1] || counts[1] < counts[10] || counts[10] < counts[500] {
		t.Fatalf("not decreasing: %d %d %d %d", counts[0], counts[1], counts[10], counts[500])
	}
	share := float64(counts[0]) / 100000
	if want := z.Weight(0); math.Abs(share-want) > 0.01 {
		t.Fatalf("rank 0 share %.4f, want about %.4f", share, want)
	}
}

func TestSpreadAndRound(t *testing.T) {
	s := Spread([]float64{1, 1, 1, 1})
	if s.CV != 0 || s.MaxOverAvg != 1 || s.MinOverAvg != 1 {
		t.Fatalf("even spread: %+v", s)
	}
	s = Spread([]float64{4, 0, 0, 0})
	if s.MaxOverAvg != 4 || s.MinOverAvg != 0 || s.CV != 1.732 {
		t.Fatalf("one hot node: %+v", s)
	}
	if Round(1.23456, 2) != 1.23 || Round(-1.235, 2) != -1.24 {
		t.Fatal("Round")
	}
	if (Spread(nil) != LoadStats{}) {
		t.Fatal("empty spread")
	}
}
