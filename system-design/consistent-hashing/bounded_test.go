// Unit tests for bounded.go in the consistent-hashing package.
//
// Author: Animesh Kumar Dubey

package chash

import (
	"errors"
	"math"
	"testing"
)

func TestBoundedLoadRejectsFactorsAtOrBelowOne(t *testing.T) {
	for _, f := range []float64{0, 1, 0.9, 1.0004, math.NaN()} {
		if _, err := NewBoundedLoad(NewRing(10, "a"), f); !errors.Is(err, ErrBadFactor) {
			t.Fatalf("factor %v: %v", f, err)
		}
	}
}

// A hot key: plain consistent hashing sends every request to one node;
// bounded load caps that node and spills the rest clockwise.
func TestBoundedLoadCapsAHotKey(t *testing.T) {
	ring := NewRing(50, "a", "b", "c", "d")
	b, err := NewBoundedLoad(ring, 1.25)
	if err != nil {
		t.Fatal(err)
	}
	owner, _ := ring.Get("hot")
	pref, _ := ring.Replicas("hot", 4)
	displaced := 0
	for i := 0; i < 100; i++ {
		n, moved, err := b.Acquire("hot")
		if err != nil {
			t.Fatal(err)
		}
		if moved {
			displaced++
		} else if n != owner {
			t.Fatalf("not displaced but went to %s, owner %s", n, owner)
		}
	}
	loads := b.Loads()
	for n, l := range loads {
		// The cap when the last request arrived: ceil(1.25 * 100 / 4) = 32.
		if l > 32 {
			t.Fatalf("%s has %d > 32: %v", n, l, loads)
		}
	}
	if loads[owner] != 32 || displaced != 68 {
		t.Fatalf("loads %v displaced %d", loads, displaced)
	}
	// The owner fills first, then the node holding the second copy.
	if loads[pref[1]] < loads[pref[3]] {
		t.Fatalf("overflow skipped the next node clockwise: %v pref %v", loads, pref)
	}
	if b.Capacity() != 32 { // ceil(1.25 * 101 / 4) = ceil(31.56)
		t.Fatalf("capacity %d", b.Capacity())
	}
}

func TestBoundedLoadReleaseLetsKeysGoHome(t *testing.T) {
	ring := NewRing(50, "a", "b")
	b, _ := NewBoundedLoad(ring, 1.5)
	owner, _ := ring.Get("k")
	var got []string
	for i := 0; i < 4; i++ {
		n, _, _ := b.Acquire("k")
		got = append(got, n)
	}
	for _, n := range got {
		if err := b.Release(n); err != nil {
			t.Fatal(err)
		}
	}
	if n, moved, _ := b.Acquire("k"); n != owner || moved {
		t.Fatalf("after releasing everything the key went to %s (moved %v)", n, moved)
	}
	if err := b.Release("nobody"); !errors.Is(err, ErrUnknownNode) {
		t.Fatalf("release unknown: %v", err)
	}
}

func TestBoundedLoadEmptyRing(t *testing.T) {
	b, _ := NewBoundedLoad(NewRing(10), 1.25)
	if _, _, err := b.Acquire("k"); !errors.Is(err, ErrEmptyRing) {
		t.Fatalf("empty ring: %v", err)
	}
	if b.Capacity() != 0 {
		t.Fatal("capacity of empty ring")
	}
}

// Whatever the keys, no node exceeds ceil(factor * total / n).
func TestBoundedLoadInvariantHoldsForManyKeys(t *testing.T) {
	b, _ := NewBoundedLoad(NewRing(5, "a", "b", "c", "d", "e"), 1.1)
	for i, k := range keys(2000) {
		if _, _, err := b.Acquire(k); err != nil {
			t.Fatal(err)
		}
		limit := int(math.Ceil(1.1 * float64(i+1) / 5))
		for n, l := range b.Loads() {
			if l > limit {
				t.Fatalf("after %d requests %s has %d > %d", i+1, n, l, limit)
			}
		}
	}
}
