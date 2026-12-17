// Unit tests for ring.go in the distributed-cache package.
//
// Author: Animesh Kumar Dubey

package dcache

import "testing"

func TestRingReplicasAreDistinctAndStable(t *testing.T) {
	r := newRing(160, []string{"a", "b", "c"})
	for i := 0; i < 500; i++ {
		reps := r.replicas(key(i), 2)
		if len(reps) != 2 || reps[0] == reps[1] {
			t.Fatalf("%s: %v", key(i), reps)
		}
		if again := r.replicas(key(i), 2); again[0] != reps[0] || again[1] != reps[1] {
			t.Fatal("not stable")
		}
	}
	if got := r.replicas("k", 5); len(got) != 3 {
		t.Fatalf("asking for more replicas than nodes: %v", got)
	}
	if newRing(0, nil).replicas("k", 2) != nil {
		t.Fatal("empty ring")
	}
}

// Same function as ../consistent-hashing Hash32 (pinned there too).
func TestHash32MatchesTheConsistentHashingLesson(t *testing.T) {
	if hash32("key-0") != 0xf4b7e6b1 {
		t.Fatalf("hash32 = %#x", hash32("key-0"))
	}
}
