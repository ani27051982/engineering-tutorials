// Unit tests for zone.go.
//
// Author: Animesh Kumar Dubey

package lb

import (
	"math"
	"math/rand/v2"
	"testing"
)

func zonedPool() []*Backend {
	var bs []*Backend
	for i, z := range []string{"A", "A", "A", "A", "B", "B", "C", "C"} {
		b := NewBackend(string(rune('a'+i)), 1)
		b.Zone = z
		bs = append(bs, b)
	}
	return bs
}

func TestZoneAwareStaysLocalWhenHealthy(t *testing.T) {
	z := NewZoneAware("A", 1.4, rand.New(rand.NewPCG(1, 1)), zonedPool()...)
	if got := ZoneCounts(z, 1000, nil); got["A"] != 1000 {
		t.Fatalf("healthy local zone should take everything: %v", got)
	}
}

func TestZoneAwareSpillsProportionally(t *testing.T) {
	bs := zonedPool()
	z := NewZoneAware("A", 1.4, rand.New(rand.NewPCG(2, 2)), bs...)
	cases := []struct {
		dead  int // how many of A's 4 backends are down
		share float64
	}{{1, 1}, {2, 0.7}, {3, 0.35}, {4, 0}}
	for _, c := range cases {
		dead := map[*Backend]bool{}
		for i := 0; i < c.dead; i++ {
			dead[bs[i]] = true
		}
		alive := func(b *Backend) bool { return !dead[b] }
		if got := z.LocalShare(alive); math.Abs(got-c.share) > 1e-9 {
			t.Fatalf("%d dead: share %v want %v", c.dead, got, c.share)
		}
		counts := ZoneCounts(z, 4000, alive)
		if frac := float64(counts["A"]) / 4000; math.Abs(frac-c.share) > 0.03 {
			t.Fatalf("%d dead: %v local, want about %v (%v)", c.dead, frac, c.share, counts)
		}
		if counts["error"] != 0 {
			t.Fatalf("%d dead: errors %v", c.dead, counts)
		}
	}
}

func TestZoneAwareFallsBackAcrossZones(t *testing.T) {
	bs := zonedPool()
	z := NewZoneAware("A", 1.4, nil, bs...)
	onlyLocal := func(b *Backend) bool { return b.Zone == "A" }
	// Remote zones all down: everything stays local even when the draw
	// says spill over.
	if got := ZoneCounts(z, 500, onlyLocal); got["A"] != 500 {
		t.Fatalf("%v", got)
	}
	if _, err := z.Pick("", func(*Backend) bool { return false }); err != ErrNoBackend {
		t.Fatalf("all down: %v", err)
	}
}
