// Unit tests for active_health.go: thresholds, jitter and add/remove.
//
// Author: Animesh Kumar Dubey

package lb

import (
	"context"
	"errors"
	"math/rand/v2"
	"testing"
	"time"
)

func TestActiveHealthThresholds(t *testing.T) {
	clk := newFakeClock()
	down := false
	b := NewBackend("b", 1)
	probe := func(context.Context, *Backend) error {
		if down {
			return errors.New("refused")
		}
		return nil
	}
	a := NewActiveHealth(ActiveHealthConfig{Interval: time.Second, UnhealthyThreshold: 3, HealthyThreshold: 2}, probe, clk.now, nil, b)
	tick := func() []Transition {
		tr := a.Tick(context.Background())
		clk.advance(time.Second)
		return tr
	}
	tick()
	down = true
	if len(tick()) != 0 || len(tick()) != 0 || !a.Healthy(b) {
		t.Fatal("unhealthy before 3 failed probes")
	}
	if tr := tick(); len(tr) != 1 || tr[0].Healthy || a.Healthy(b) {
		t.Fatalf("3rd failure should mark it unhealthy: %+v", tr)
	}
	down = false
	if len(tick()) != 0 || a.Healthy(b) {
		t.Fatal("one success is not enough")
	}
	if tr := tick(); len(tr) != 1 || !tr[0].Healthy || !a.Healthy(b) {
		t.Fatalf("2nd success should mark it healthy: %+v", tr)
	}
}

func TestActiveHealthJitterSpreadsProbes(t *testing.T) {
	run := func(jitter float64) int {
		clk := newFakeClock()
		bs := pool(10)
		a := NewActiveHealth(ActiveHealthConfig{Interval: 5 * time.Second, Jitter: jitter},
			func(context.Context, *Backend) error { return nil }, clk.now, rand.New(rand.NewPCG(1, 1)), bs...)
		var all []time.Time
		for ms := 0; ms <= 60_000; ms += 10 {
			a.Tick(context.Background())
			clk.advance(10 * time.Millisecond)
		}
		for _, b := range bs {
			all = append(all, a.ProbeTimes(b)...)
			if n := len(a.ProbeTimes(b)); n < 10 || n > 16 {
				t.Fatalf("jitter %v: %s probed %d times in 60 s at a 5 s interval", jitter, b.Name, n)
			}
		}
		return DistinctProbeMillis(all, 5*time.Second)
	}
	if got := run(0); got != 1 {
		t.Fatalf("without jitter every probe should share one offset, got %d", got)
	}
	if got := run(0.2); got < 50 {
		t.Fatalf("with jitter probes should spread out, got %d distinct offsets", got)
	}
}

func TestActiveHealthAddRemoveAndUnknown(t *testing.T) {
	clk := newFakeClock()
	calls := 0
	a := NewActiveHealth(ActiveHealthConfig{}, func(context.Context, *Backend) error { calls++; return nil }, clk.now, nil)
	b := NewBackend("x", 1)
	if !a.Healthy(b) {
		t.Fatal("unknown backends are healthy")
	}
	a.Add(b)
	a.Tick(context.Background())
	a.Remove(b)
	clk.advance(time.Minute)
	a.Tick(context.Background())
	if calls != 1 {
		t.Fatalf("probed %d times, want 1 (removed backends are not probed)", calls)
	}
}
