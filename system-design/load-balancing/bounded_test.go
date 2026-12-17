// Unit tests for bounded.go: consistent hashing with bounded loads.
//
// Author: Animesh Kumar Dubey

package lb

import (
	"fmt"
	"testing"
)

func TestBoundedLoadCapsTheHotKeyBackend(t *testing.T) {
	bs := pool(4)
	ring := NewConsistentHash(160, bs...)
	s := NewBoundedLoadHash(ring, 1.25)
	// 100 requests for the same hot key held open at once.
	for i := 0; i < 100; i++ {
		limit := s.Limit(nil)
		b, err := s.Pick("hot", nil)
		if err != nil {
			t.Fatal(err)
		}
		if b.Active() >= limit {
			t.Fatalf("request %d went to %s with %d in flight, limit %d", i, b.Name, b.Active(), limit)
		}
		b.Acquire()
	}
	for _, b := range bs {
		if b.Active() > 32 { // ceil(1.25 * 100 / 4) = 32
			t.Fatalf("%s carries %d of 100", b.Name, b.Active())
		}
	}
}

func TestBoundedLoadKeepsAffinityWhenBalanced(t *testing.T) {
	bs := pool(4)
	ring := NewConsistentHash(160, bs...)
	s := NewBoundedLoadHash(ring, 1.25)
	for i := 0; i < 1000; i++ {
		k := fmt.Sprintf("user-%d", i)
		home, _ := ring.Pick(k, nil)
		got, _ := s.Pick(k, nil) // nothing in flight: no backend is over the bound
		if got != home {
			t.Fatalf("%s moved from %s to %s on an idle pool", k, home.Name, got.Name)
		}
	}
}
