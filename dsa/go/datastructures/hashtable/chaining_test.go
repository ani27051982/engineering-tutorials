// Unit tests for chaining.go in the hashtable package.
//
// Author: Animesh Kumar Dubey

package hashtable

import (
	"errors"
	"math/rand"
	"slices"
	"testing"
)

// checkChainingInvariants verifies bucket placement, uniqueness, size and
// the load factor.
func checkChainingInvariants(t *testing.T, h *ChainingHashTable) {
	t.Helper()
	seen := map[int]bool{}
	for b, chain := range h.buckets {
		for _, e := range chain {
			if bucket(e.Key, len(h.buckets)) != b {
				t.Fatalf("key %d in bucket %d, want %d", e.Key, b, bucket(e.Key, len(h.buckets)))
			}
			if seen[e.Key] {
				t.Fatalf("key %d stored twice", e.Key)
			}
			seen[e.Key] = true
		}
	}
	if len(seen) != h.size || exceedsLoadFactor(h.size, len(h.buckets)) {
		t.Fatalf("size %d, %d keys stored, capacity %d", h.size, len(seen), len(h.buckets))
	}
}

func TestBucketIsFlooredModulo(t *testing.T) {
	for _, c := range []struct{ key, capacity, want int }{{-1, 8, 7}, {-8, 8, 0}, {-9, 8, 7}, {17, 8, 1}, {0, 8, 0}} {
		if got := bucket(c.key, c.capacity); got != c.want {
			t.Errorf("bucket(%d, %d) = %d, want %d", c.key, c.capacity, got, c.want)
		}
	}
}

func TestChainingEmpty(t *testing.T) {
	h := NewChaining()
	if _, err := h.Get(1); !errors.Is(err, ErrKeyNotFound) {
		t.Errorf("Get on empty: %v", err)
	}
	if h.Remove(1) || h.Contains(1) || !h.IsEmpty() || h.Capacity() != InitialCapacity {
		t.Error("fresh table state")
	}
	if h.Keys() == nil || h.Items() == nil {
		t.Error("Keys/Items must be non-nil")
	}
}

func TestChainingCollisionsAndUpdate(t *testing.T) {
	h := NewChaining()
	for _, k := range []int{1, 9, 17, -7} { // all bucket 1 of 8
		if !h.Put(k, k*2) {
			t.Fatalf("Put(%d) reported an existing key", k)
		}
	}
	if len(h.buckets[1]) != 4 {
		t.Fatalf("chain 1 has %d entries, want 4", len(h.buckets[1]))
	}
	if h.Put(9, 99) || h.Size() != 4 {
		t.Fatal("updating 9 must return false and keep the size")
	}
	if v, _ := h.Get(9); v != 99 {
		t.Fatalf("Get(9) = %d", v)
	}
	if !h.Remove(9) || h.Remove(9) || h.Contains(9) {
		t.Fatal("Remove(9)")
	}
	checkChainingInvariants(t, h)
	if !slices.Equal(h.Keys(), []int{-7, 1, 17}) {
		t.Fatalf("Keys = %v", h.Keys())
	}
	if got := h.Items(); !slices.Equal(got, []Entry{{-7, -14}, {1, 2}, {17, 34}}) {
		t.Fatalf("Items = %v", got)
	}
}

func TestChainingGrowsAtLoadFactor(t *testing.T) {
	h := NewChaining()
	for k := 0; k < 6; k++ { // 4*6 <= 3*8
		h.Put(k, k)
	}
	if h.Capacity() != 8 {
		t.Fatalf("capacity %d after 6 keys, want 8", h.Capacity())
	}
	h.Put(6, 6) // 4*7 > 24: doubles first
	if h.Capacity() != 16 {
		t.Fatalf("capacity %d after 7 keys, want 16", h.Capacity())
	}
	checkChainingInvariants(t, h)
}

func TestChainingMatchesBuiltinMap(t *testing.T) {
	rng := rand.New(rand.NewSource(5))
	h := NewChaining()
	model := map[int]int{}
	for step := 0; step < 5000; step++ {
		k := rng.Intn(200) - 100
		switch rng.Intn(3) {
		case 0, 1:
			_, existed := model[k]
			if h.Put(k, step) == existed {
				t.Fatalf("step %d: Put(%d) new=%v but existed=%v", step, k, !existed, existed)
			}
			model[k] = step
		default:
			_, existed := model[k]
			if h.Remove(k) != existed {
				t.Fatalf("step %d: Remove(%d)", step, k)
			}
			delete(model, k)
		}
	}
	checkChainingInvariants(t, h)
	for k, v := range model {
		if got, err := h.Get(k); got != v || err != nil {
			t.Fatalf("Get(%d) = %d, %v; want %d", k, got, err, v)
		}
	}
	if h.Size() != len(model) {
		t.Fatalf("size %d, model %d", h.Size(), len(model))
	}
}
