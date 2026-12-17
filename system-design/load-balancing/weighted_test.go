// Unit tests for weighted.go in the load-balancing package.
//
// Author: Animesh Kumar Dubey

package lb

import (
	"errors"
	"testing"
)

func TestSmoothWeightedMatchesNginxSequence(t *testing.T) {
	bs := []*Backend{NewBackend("a", 5), NewBackend("b", 1), NewBackend("c", 1)}
	got := picks(t, NewSmoothWeightedRoundRobin(bs...), 7, "", nil)
	// The sequence documented in nginx's source for weights 5,1,1.
	want := []string{"a", "a", "b", "a", "c", "a", "a"}
	if !equal(got, want) {
		t.Fatalf("got %v want %v", got, want)
	}
}

func TestSmoothWeightedHonoursWeightsOverAWindow(t *testing.T) {
	bs := []*Backend{NewBackend("a", 3), NewBackend("b", 2), NewBackend("c", 1)}
	s := NewSmoothWeightedRoundRobin(bs...)
	counts := map[string]int{}
	for _, n := range picks(t, s, 60, "", nil) { // 10 full windows of 6
		counts[n]++
	}
	if counts["a"] != 30 || counts["b"] != 20 || counts["c"] != 10 {
		t.Fatalf("counts %v", counts)
	}
}

func TestSmoothWeightedZeroWeightBecomesOne(t *testing.T) {
	if NewBackend("x", 0).Weight != 1 {
		t.Fatal("weight 0 should be clamped to 1")
	}
}

func TestSmoothWeightedAllDead(t *testing.T) {
	if _, err := NewSmoothWeightedRoundRobin(pool(2)...).Pick("", noneAlive); !errors.Is(err, ErrNoBackend) {
		t.Fatalf("got %v", err)
	}
}
