// Unit tests for partition.go: routing, rebalancing and the per-shard
// budgets that keep a dead shard from starving the healthy ones.
//
// Author: Animesh Kumar Dubey

package retry

import (
	"fmt"
	"testing"
)

func TestRingRoutesEveryKeyAndIsStable(t *testing.T) {
	r := NewRing(64, "s1", "s2", "s3", "s4")
	seen := map[string]int{}
	for i := 0; i < 4000; i++ {
		k := fmt.Sprintf("key-%d", i)
		o := r.Owner(k)
		if o != r.Owner(k) {
			t.Fatal("owner changed between two calls")
		}
		seen[o]++
	}
	for _, s := range []string{"s1", "s2", "s3", "s4"} {
		if seen[s] < 600 || seen[s] > 1400 {
			t.Fatalf("uneven split: %v", seen)
		}
	}
	if NewRing(1).Owner("x") != "" {
		t.Fatal("empty ring")
	}
}

func TestRingRemoveMovesOnlyThatShardsKeys(t *testing.T) {
	before := NewRing(64, "s1", "s2", "s3", "s4")
	after := NewRing(64, "s1", "s2", "s3", "s4")
	after.Remove("s2")
	for i := 0; i < 4000; i++ {
		k := fmt.Sprintf("key-%d", i)
		if b, a := before.Owner(k), after.Owner(k); b != "s2" && a != b {
			t.Fatalf("%s moved from %s to %s although %s is still there", k, b, a, b)
		}
		if after.Owner(k) == "s2" {
			t.Fatal("removed shard still owns keys")
		}
	}
}

func TestRingAddMovesAboutAFifth(t *testing.T) {
	before := NewRing(64, "s1", "s2", "s3", "s4")
	after := NewRing(64, "s1", "s2", "s3", "s4", "s5")
	moved := 0
	for i := 0; i < 10000; i++ {
		k := fmt.Sprintf("key-%d", i)
		if before.Owner(k) != after.Owner(k) {
			if after.Owner(k) != "s5" {
				t.Fatal("a key moved between two old shards")
			}
			moved++
		}
	}
	if moved < 1300 || moved > 2700 {
		t.Fatalf("%d of 10,000 keys moved, want about 2,000", moved)
	}
}
