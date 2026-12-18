// Unit tests of partitioning: jobs spread evenly by job id, rendezvous
// hashing moves few partitions when a node joins or leaves, and the
// backoff schedule is capped and jittered within its bounds.
//
// Author: Animesh Kumar Dubey

package scheduler

import (
	"fmt"
	"math/rand/v2"
	"testing"
	"time"
)

func TestPartitionOfIsStableAndEven(t *testing.T) {
	counts := make([]int, 64)
	for i := 0; i < 64000; i++ {
		id := fmt.Sprintf("job-%06d", i)
		p := PartitionOf(id, 64)
		if p != PartitionOf(id, 64) || p < 0 || p >= 64 {
			t.Fatalf("partition %d for %s", p, id)
		}
		counts[p]++
	}
	for p, c := range counts {
		if c < 850 || c > 1150 {
			t.Fatalf("partition %d has %d of 64,000 jobs (want about 1,000)", p, c)
		}
	}
}

func TestRendezvousMovesOnlyTheLeavingNodesPartitions(t *testing.T) {
	before := []string{"a", "b", "c", "d"}
	after := []string{"a", "c", "d"} // b leaves
	moved := 0
	for p := 0; p < 256; p++ {
		x, y := PreferredOwner(p, before), PreferredOwner(p, after)
		if x != y {
			moved++
			if x != "b" {
				t.Fatalf("partition %d moved from %s, which did not leave", p, x)
			}
		}
	}
	if moved == 0 || moved > 100 {
		t.Fatalf("%d of 256 partitions moved", moved)
	}
	asg := Assignment(256, before)
	total := 0
	for _, ps := range asg {
		total += len(ps)
	}
	if total != 256 {
		t.Fatalf("assignment covers %d partitions", total)
	}
}

func TestBackoff(t *testing.T) {
	b := Backoff{Base: 10 * time.Second, Max: 5 * time.Minute, Factor: 2, Jitter: JitterFull}
	want := []time.Duration{10 * time.Second, 20 * time.Second, 40 * time.Second, 80 * time.Second,
		160 * time.Second, 300 * time.Second, 300 * time.Second}
	for n, w := range want {
		if got := b.Ceiling(n + 1); got != w {
			t.Fatalf("ceiling of retry %d: %v, want %v", n+1, got, w)
		}
	}
	rnd := rand.New(rand.NewPCG(1, 2))
	for _, mode := range []string{JitterNone, JitterFull, JitterEqual} {
		b.Jitter = mode
		for n := 1; n <= 8; n++ {
			for k := 0; k < 100; k++ {
				d, c := b.Delay(n, rnd), b.Ceiling(n)
				lo := time.Duration(0)
				switch mode {
				case JitterNone:
					lo = c
				case JitterEqual:
					lo = c / 2
				}
				if d < lo || d > c {
					t.Fatalf("%s retry %d: delay %v outside [%v, %v]", mode, n, d, lo, c)
				}
			}
		}
	}
}
