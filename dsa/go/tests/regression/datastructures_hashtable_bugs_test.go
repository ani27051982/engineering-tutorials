//go:build regression

// Regression tests: datastructures hashtable bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"fmt"
	"slices"
	"testing"
	"time"

	"tutorials/dsa/datastructures/hashtable"
)

// Named bug regressions for the hash tables.

// Bug (probing_remove_leaves_tombstone_not_empty): Remove emptied the slot,
// cutting the probe sequence: 1, 9 and 17 share bucket 1 of 8, and after
// removing 9 the lookup of 17 stopped at the hole.
func TestDSProbingRemoveLeavesTombstoneNotEmpty(t *testing.T) {
	h := hashtable.NewLinearProbing()
	for _, k := range []int{1, 9, 17} {
		h.Put(k, k*10)
	}
	h.Remove(9)
	if v, err := h.Get(17); err != nil || v != 170 {
		t.Fatalf("Get(17) after Remove(9) = %d, %v; want 170", v, err)
	}
	if h.Put(17, 171) { // the update must find the key past the tombstone
		t.Fatalf("Put(17) treated an existing key as new: size %d", h.Size())
	}
	if h.Size() != 2 || !slices.Equal(h.Keys(), []int{1, 17}) {
		t.Fatalf("Size = %d Keys = %v, want 2 [1 17]", h.Size(), h.Keys())
	}
}

// Bug (probing_tombstones_count_toward_load_factor): if tombstones did not
// count toward the load factor, insert/remove churn filled every slot with
// tombstones and the lookup of a missing key probed forever.
func TestDSProbingTombstonesCountTowardLoadFactor(t *testing.T) {
	withDeadline(t, 2*time.Second, func() string {
		h := hashtable.NewLinearProbing()
		for k := 0; k < 1000; k++ { // at most one live key at a time
			h.Put(k, k)
			h.Remove(k)
			if h.Contains(-1) { // a miss must terminate
				return "Contains(-1) = true"
			}
		}
		if h.Capacity() != hashtable.InitialCapacity || h.Size() != 0 {
			return fmt.Sprintf("capacity %d size %d, want %d and 0", h.Capacity(), h.Size(), hashtable.InitialCapacity)
		}
		return ""
	})
}

// Bug (hash_negative_keys_use_floored_modulo): Go's -1 % 8 is -1, an
// out-of-range bucket; the floored modulo maps it to 7.
func TestDSHashNegativeKeysUseFlooredModulo(t *testing.T) {
	for name, h := range map[string]DSHashTable{"chaining": hashtable.NewChaining(), "probing": hashtable.NewLinearProbing()} {
		for _, k := range []int{-1, -7, -8, -9, 7} {
			h.Put(k, k)
		}
		for _, k := range []int{-1, -7, -8, -9, 7} {
			if v, err := h.Get(k); err != nil || v != k {
				t.Fatalf("%s: Get(%d) = %d, %v", name, k, v, err)
			}
		}
		if got := h.Keys(); !slices.Equal(got, []int{-9, -8, -7, -1, 7}) {
			t.Fatalf("%s: Keys = %v", name, got)
		}
	}
}

// Bug (hash_update_does_not_grow_or_double_count): Put on an existing key
// incremented the size and could trigger a resize.
func TestDSHashUpdateDoesNotGrowOrDoubleCount(t *testing.T) {
	for name, h := range map[string]DSHashTable{"chaining": hashtable.NewChaining(), "probing": hashtable.NewLinearProbing()} {
		for k := 0; k < 6; k++ { // 6 keys: 4*6 == 3*8, exactly at the load factor
			h.Put(k, k)
		}
		for round := 0; round < 3; round++ {
			for k := 0; k < 6; k++ {
				if h.Put(k, 100+k) {
					t.Fatalf("%s: Put(%d) on an existing key returned true", name, k)
				}
			}
		}
		if h.Size() != 6 || h.Capacity() != 8 {
			t.Fatalf("%s: size %d capacity %d, want 6 and 8", name, h.Size(), h.Capacity())
		}
		if v, _ := h.Get(5); v != 105 {
			t.Fatalf("%s: Get(5) = %d, want 105", name, v)
		}
	}
}
