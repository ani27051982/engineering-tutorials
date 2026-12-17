// Unit tests for spread.go in the consistent-hashing package.
//
// Author: Animesh Kumar Dubey

package chash

import (
	"errors"
	"testing"
)

func TestMoreVirtualNodesSpreadKeysMoreEvenly(t *testing.T) {
	nodes := []string{"a", "b", "c", "d"}
	ks := keys(10000)
	few, _ := MeasureSpread(NewRing(1, nodes...), nodes, ks)
	many, _ := MeasureSpread(NewRing(500, nodes...), nodes, ks)
	if many.MaxOverMeanPermille >= few.MaxOverMeanPermille {
		t.Fatalf("500 vnodes (%d) not better than 1 (%d)", many.MaxOverMeanPermille, few.MaxOverMeanPermille)
	}
	if many.MaxOverMeanPermille > 1100 {
		t.Fatalf("500 vnodes still %d permille of mean", many.MaxOverMeanPermille)
	}
}

func TestMeasureSpreadEdgeCases(t *testing.T) {
	s, err := MeasureSpread(NewRing(10, "a"), []string{"a", "idle"}, keys(10))
	if err != nil || s.Counts["idle"] != 0 || s.Counts["a"] != 10 {
		t.Fatalf("%+v %v", s, err)
	}
	if s.MinOverMeanPermille != 0 || s.MaxOverMeanPermille != 2000 {
		t.Fatalf("permille %+v", s)
	}
	if _, err := MeasureSpread(NewRing(10), nil, keys(1)); !errors.Is(err, ErrEmptyRing) {
		t.Fatalf("empty ring: %v", err)
	}
	if s, _ := MeasureSpread(NewRing(10, "a"), []string{"a"}, nil); s.MaxOverMeanPermille != 0 {
		t.Fatalf("no keys: %+v", s)
	}
	if got := SortedNames(map[string]int{"b": 1, "a": 2}); got[0] != "a" {
		t.Fatalf("SortedNames %v", got)
	}
}

func TestModNMovesMostKeys(t *testing.T) {
	ks := keys(5000)
	m, err := MeasureMovement(NewModN("a", "b", "c", "d"), NewModN("a", "b", "c", "d", "e"), []string{"a", "b", "c", "d"}, ks)
	if err != nil {
		t.Fatal(err)
	}
	if m.MovedPermille < 700 { // theory: 1 - 1/5 = 800
		t.Fatalf("hash mod N moved only %d permille", m.MovedPermille)
	}
	if m.BetweenSurvivors == 0 {
		t.Fatal("hash mod N should shuffle keys between surviving nodes")
	}
	if _, err := NewModN().Get("k"); !errors.Is(err, ErrEmptyRing) {
		t.Fatalf("empty ModN: %v", err)
	}
	if _, err := MeasureMovement(NewModN(), NewModN("a"), nil, ks); err == nil {
		t.Fatal("want error from empty before")
	}
	if _, err := MeasureMovement(NewModN("a"), NewModN(), nil, ks); err == nil {
		t.Fatal("want error from empty after")
	}
}

func TestCompareAssignments(t *testing.T) {
	m := CompareAssignments([]string{"a", "b", "c", "a"}, []string{"a", "c", "e", "a"}, map[string]bool{"a": true, "b": true, "c": true})
	if m.Moved != 2 || m.BetweenSurvivors != 1 || m.MovedPermille != 500 {
		t.Fatalf("%+v", m)
	}
	if (CompareAssignments(nil, nil, nil) != Movement{}) {
		t.Fatal("empty comparison")
	}
}
