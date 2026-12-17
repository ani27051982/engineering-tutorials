// Unit tests for linear_probing.go in the hashtable package.
//
// Author: Animesh Kumar Dubey

package hashtable

import (
	"errors"
	"math/rand"
	"slices"
	"testing"
)

// checkProbingInvariants verifies counts, the load factor (which keeps
// EMPTY slots around) and that every key is reachable from its bucket
// without crossing an EMPTY slot.
func checkProbingInvariants(t *testing.T, h *LinearProbingHashTable) {
	t.Helper()
	capacity := len(h.slots)
	live, tombs := 0, 0
	for i, s := range h.slots {
		switch s.state {
		case occupied:
			live++
			for j := bucket(s.entry.Key, capacity); j != i; j = (j + 1) % capacity {
				if h.slots[j].state == empty {
					t.Fatalf("key %d at slot %d is cut off by EMPTY slot %d", s.entry.Key, i, j)
				}
			}
		case tombstone:
			tombs++
		}
	}
	if live != h.size || tombs != h.tombstones {
		t.Fatalf("counted %d live %d tombstones, recorded %d and %d", live, tombs, h.size, h.tombstones)
	}
	if exceedsLoadFactor(h.size+h.tombstones, capacity) {
		t.Fatalf("load factor exceeded: %d live + %d tombstones in %d slots", h.size, h.tombstones, capacity)
	}
}

func TestProbingEmpty(t *testing.T) {
	h := NewLinearProbing()
	if _, err := h.Get(3); !errors.Is(err, ErrKeyNotFound) {
		t.Errorf("Get on empty: %v", err)
	}
	if h.Remove(3) || h.Contains(3) || !h.IsEmpty() || h.Capacity() != InitialCapacity {
		t.Error("fresh table state")
	}
	if h.Keys() == nil || h.Items() == nil {
		t.Error("Keys/Items must be non-nil")
	}
}

func TestProbingClusterAndTombstones(t *testing.T) {
	h := NewLinearProbing()
	for _, k := range []int{1, 9, 17} { // slots 1, 2, 3
		h.Put(k, k)
	}
	h.Remove(9)
	if h.slots[2].state != tombstone {
		t.Fatalf("slot 2 state %d, want tombstone", h.slots[2].state)
	}
	if !h.Contains(17) {
		t.Fatal("17 lost behind the removed 9")
	}
	h.Put(25, 25) // reuses the tombstone at slot 2
	if h.slots[2].state != occupied || h.slots[2].entry.Key != 25 || h.tombstones != 0 {
		t.Fatalf("tombstone not reused: %+v", h.slots[2])
	}
	checkProbingInvariants(t, h)
}

func TestProbingRebuildAtSameCapacityClearsTombstones(t *testing.T) {
	h := NewLinearProbing()
	for k := 0; k < 6; k++ {
		h.Put(k, k)
	}
	for k := 0; k < 5; k++ {
		h.Remove(k) // 1 live, 5 tombstones
	}
	h.Put(100, 1) // 4*(1+5+1) > 24 but 4*(1+1) <= 24: same capacity
	if h.Capacity() != 8 || h.tombstones != 0 || h.Size() != 2 {
		t.Fatalf("capacity %d tombstones %d size %d", h.Capacity(), h.tombstones, h.Size())
	}
	checkProbingInvariants(t, h)
	if !slices.Equal(h.Keys(), []int{5, 100}) {
		t.Fatalf("Keys = %v", h.Keys())
	}
}

func TestProbingGrowsAtLoadFactor(t *testing.T) {
	h := NewLinearProbing()
	for k := 0; k < 7; k++ {
		h.Put(k*8, k) // all collide in bucket 0
	}
	if h.Capacity() != 16 {
		t.Fatalf("capacity %d, want 16", h.Capacity())
	}
	checkProbingInvariants(t, h)
}

func TestProbingMatchesBuiltinMap(t *testing.T) {
	rng := rand.New(rand.NewSource(9))
	h := NewLinearProbing()
	model := map[int]int{}
	for step := 0; step < 5000; step++ {
		k := rng.Intn(64) - 32
		if rng.Intn(2) == 0 {
			_, existed := model[k]
			if h.Put(k, step) == existed {
				t.Fatalf("step %d: Put(%d)", step, k)
			}
			model[k] = step
		} else {
			_, existed := model[k]
			if h.Remove(k) != existed {
				t.Fatalf("step %d: Remove(%d)", step, k)
			}
			delete(model, k)
		}
		checkProbingInvariants(t, h)
	}
	for k, v := range model {
		if got, err := h.Get(k); got != v || err != nil {
			t.Fatalf("Get(%d) = %d, %v; want %d", k, got, err, v)
		}
	}
}
