// Unit tests for weighted.go and the versioned, weighted Ring: weights give
// proportional shares, a weight change moves only that node's keys, and
// zone-aware replicas never share a zone.
//
// Author: Animesh Kumar Dubey

package chash

import (
	"errors"
	"testing"
)

func TestRingVersionCountsChanges(t *testing.T) {
	r := NewRing(10, "a", "b")
	if r.Version() != 1 {
		t.Fatalf("initial version %d", r.Version())
	}
	_ = r.Add("c")
	_ = r.Add("c") // duplicate: no change, no new version
	r.Remove("zzz")
	r.Remove("a")
	_ = r.SetWeight("b", 2)
	if r.Version() != 4 {
		t.Fatalf("version %d, want 4", r.Version())
	}
}

func TestWeightedNodeGetsProportionalShare(t *testing.T) {
	r := NewRing(160)
	for n, w := range map[string]int{"a": 1, "b": 2, "c": 1} {
		if err := r.AddNode(Node{Name: n, Weight: w}); err != nil {
			t.Fatal(err)
		}
	}
	s, _ := MeasureSpread(r, []string{"a", "b", "c"}, keys(20000))
	// b should hold about half the keys; allow 10% either way.
	if b := s.Counts["b"]; b < 9000 || b > 11000 {
		t.Fatalf("b holds %d of 20000, want about 10000: %v", b, s.Counts)
	}
}

func TestWeightOneMatchesPlainAdd(t *testing.T) {
	plain := NewRing(50, "a", "b", "c")
	weighted := NewRing(50)
	for _, n := range []string{"a", "b", "c"} {
		_ = weighted.AddNode(Node{Name: n, Weight: 1, Zone: "z"})
	}
	for _, k := range keys(2000) {
		p, _ := plain.Get(k)
		w, _ := weighted.Get(k)
		if p != w {
			t.Fatalf("%s: %s vs %s", k, p, w)
		}
	}
}

func TestAddNodeRejectsBadWeights(t *testing.T) {
	r := NewRing(10)
	for _, w := range []int{-1, MaxWeight + 1} {
		if err := r.AddNode(Node{Name: "a", Weight: w}); !errors.Is(err, ErrBadWeight) {
			t.Fatalf("weight %d: %v", w, err)
		}
	}
	if err := r.SetWeight("nope", 2); !errors.Is(err, ErrNoSuchNode) {
		t.Fatalf("unknown node: %v", err)
	}
	_ = r.Add("a")
	if err := r.SetWeight("a", 0); !errors.Is(err, ErrBadWeight) {
		t.Fatalf("weight 0: %v", err)
	}
}

func TestSetWeightMovesOnlyThatNodesKeys(t *testing.T) {
	r := NewRing(100)
	_ = r.AddNode(Node{Name: "a"})
	_ = r.AddNode(Node{Name: "b", Weight: 3})
	_ = r.AddNode(Node{Name: "c"})
	ks := keys(10000)
	before, _ := Assign(r, ks)
	_ = r.SetWeight("b", 1)
	after, _ := Assign(r, ks)
	moved := 0
	for i := range before {
		if before[i] != after[i] {
			moved++
			if before[i] != "b" {
				t.Fatalf("%s moved from %s, not from b", ks[i], before[i])
			}
		}
	}
	if moved < 2000 { // b goes from ~60% to ~33% of the keys
		t.Fatalf("only %d keys moved off b", moved)
	}
	// Growing back gives exactly the old ring.
	_ = r.SetWeight("b", 3)
	again, _ := Assign(r, ks)
	for i := range before {
		if before[i] != again[i] {
			t.Fatalf("%s: %s before, %s after growing back", ks[i], before[i], again[i])
		}
	}
	if s, _ := r.Spec("b"); s.Weight != 3 {
		t.Fatalf("spec %+v", s)
	}
}

func zoneRing() *Ring {
	r := NewRing(100)
	for _, n := range []Node{
		{Name: "a", Zone: "z1", Rack: "r1"}, {Name: "b", Zone: "z1", Rack: "r1"}, {Name: "c", Zone: "z1", Rack: "r2"},
		{Name: "d", Zone: "z2", Rack: "r1"}, {Name: "e", Zone: "z2", Rack: "r2"},
		{Name: "f", Zone: "z3", Rack: "r1"},
	} {
		_ = r.AddNode(n)
	}
	return r
}

func TestReplicasAcrossZonesNeverShareAZone(t *testing.T) {
	r := zoneRing()
	for _, k := range keys(3000) {
		reps, err := r.ReplicasAcross(k, 3, LevelZone)
		if err != nil {
			t.Fatal(err)
		}
		owner, _ := r.Get(k)
		if reps[0] != owner {
			t.Fatalf("%s: first replica %s is not the owner %s", k, reps[0], owner)
		}
		zones := map[string]bool{}
		for _, n := range reps {
			s, _ := r.Spec(n)
			if zones[s.Zone] {
				t.Fatalf("%s: two copies in zone %s: %v", k, s.Zone, reps)
			}
			zones[s.Zone] = true
		}
	}
}

func TestReplicasAcrossRacksAndErrors(t *testing.T) {
	r := zoneRing()
	for _, k := range keys(2000) {
		reps, err := r.ReplicasAcross(k, 5, LevelRack) // 5 racks: z1/r1 z1/r2 z2/r1 z2/r2 z3/r1
		if err != nil {
			t.Fatal(err)
		}
		racks := map[string]bool{}
		for _, n := range reps {
			s, _ := r.Spec(n)
			racks[s.Zone+"/"+s.Rack] = true
		}
		if len(racks) != 5 {
			t.Fatalf("%s: %v share a rack", k, reps)
		}
	}
	if _, err := r.ReplicasAcross("k", 4, LevelZone); !errors.Is(err, ErrTooFewDomains) {
		t.Fatalf("4 copies over 3 zones: %v", err)
	}
	if _, err := r.ReplicasAcross("k", 6, LevelRack); !errors.Is(err, ErrTooFewDomains) {
		t.Fatalf("6 copies over 5 racks: %v", err)
	}
	if _, err := r.ReplicasAcross("k", 7, LevelNode); !errors.Is(err, ErrTooFewNodes) {
		t.Fatalf("7 copies over 6 nodes: %v", err)
	}
	if _, err := NewRing(10).ReplicasAcross("k", 1, LevelZone); !errors.Is(err, ErrEmptyRing) {
		t.Fatalf("empty: %v", err)
	}
	// Node level is exactly Replicas.
	a, _ := r.ReplicasAcross("user-42", 3, LevelNode)
	b, _ := r.Replicas("user-42", 3)
	if a[0] != b[0] || a[1] != b[1] || a[2] != b[2] {
		t.Fatalf("%v vs %v", a, b)
	}
	// Nodes without a zone are each their own zone.
	plain := NewRing(10, "x", "y")
	if _, err := plain.ReplicasAcross("k", 2, LevelZone); err != nil {
		t.Fatal(err)
	}
}

func TestParseLevel(t *testing.T) {
	for _, l := range []Level{LevelNode, LevelRack, LevelZone} {
		if got, ok := ParseLevel(l.String()); !ok || got != l {
			t.Fatalf("%v", l)
		}
	}
	if _, ok := ParseLevel("region"); ok {
		t.Fatal("region accepted")
	}
}

func TestWeightedRendezvousIsProportionalAndMinimal(t *testing.T) {
	w := map[string]float64{"a": 1, "b": 2, "c": 1}
	hrw := NewWeightedRendezvous(w)
	ks := keys(20000)
	s, _ := MeasureSpread(hrw, []string{"a", "b", "c"}, ks)
	if b := s.Counts["b"]; b < 9500 || b > 10500 {
		t.Fatalf("b holds %d of 20000: %v", b, s.Counts)
	}
	before, _ := Assign(hrw, ks)
	if !hrw.Remove("a") || hrw.Remove("a") {
		t.Fatal("remove")
	}
	after, _ := Assign(hrw, ks)
	for i := range before {
		if before[i] != after[i] && before[i] != "a" {
			t.Fatalf("%s moved from %s", ks[i], before[i])
		}
	}
	if _, err := NewWeightedRendezvous(map[string]float64{"x": 0}).Get("k"); !errors.Is(err, ErrEmptyRing) {
		t.Fatalf("empty: %v", err)
	}
}

// Two nodes in one zone with no rack given used to share one rack "z1/".
func TestNodeWithoutARackIsItsOwnRack(t *testing.T) {
	r := NewRing(50)
	_ = r.AddNode(Node{Name: "x", Zone: "z1"})
	_ = r.AddNode(Node{Name: "y", Zone: "z1"})
	if reps, err := r.ReplicasAcross("k", 2, LevelRack); err != nil || len(reps) != 2 {
		t.Fatalf("%v %v", reps, err)
	}
	if _, err := r.ReplicasAcross("k", 2, LevelZone); !errors.Is(err, ErrTooFewDomains) {
		t.Fatalf("one zone holds two copies: %v", err)
	}
}

// Points 9948 and 10142 of node-1321 share a hash. Going from weight 64 to
// 63 drops the second; dropping by hash value took the first away as well.
func TestSetWeightKeepsAPointThatSharesItsHashWithADroppedOne(t *testing.T) {
	const name = "node-1321"
	if Hash32(name+"#9948") != Hash32(name+"#10142") {
		t.Fatal("the two points no longer collide; the test needs another pair")
	}
	r, fresh := NewRing(160), NewRing(160)
	_ = r.AddNode(Node{Name: name, Weight: 64})
	_ = r.SetWeight(name, 63)
	_ = fresh.AddNode(Node{Name: name, Weight: 63})
	if len(r.points) != len(fresh.points) || len(r.points) != 160*63 {
		t.Fatalf("%d points after SetWeight, %d on a fresh ring", len(r.points), len(fresh.points))
	}
}
