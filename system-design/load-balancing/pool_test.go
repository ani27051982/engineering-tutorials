// Unit tests for pool.go: slow start, draining and versioned updates.
//
// Author: Animesh Kumar Dubey

package lb

import (
	"math"
	"testing"
	"time"
)

func TestSlowStartRamp(t *testing.T) {
	clk := newFakeClock()
	warm := NewBackend("warm", 1)
	p := NewPool(PoolConfig{SlowStart: 30 * time.Second, SlowStartMinPercent: 10}, clk.now, warm)
	d := NewBackend("d", 4)
	p.Add(d)
	cases := []struct {
		at   time.Duration
		want float64
	}{{0, 0.1}, {3 * time.Second, 0.1}, {15 * time.Second, 0.5}, {29 * time.Second, 29.0 / 30}, {30 * time.Second, 1}, {time.Hour, 1}}
	start := clk.now()
	for _, c := range cases {
		clk.t = start.Add(c.at)
		if got := p.SlowStartFactor(d); math.Abs(got-c.want) > 1e-9 {
			t.Fatalf("at %v factor %v want %v", c.at, got, c.want)
		}
	}
	if p.SlowStartFactor(warm) != 1 || p.EffectiveWeight(d) != 4 {
		t.Fatal("initial members are at full weight; d ends at weight 4")
	}
}

func TestDrainingStopsNewWorkAndWaitsForInFlight(t *testing.T) {
	clk := newFakeClock()
	a, b := NewBackend("a", 1), NewBackend("b", 1)
	p := NewPool(PoolConfig{DrainTimeout: 30 * time.Second}, clk.now, a, b)
	b.Acquire() // a request in flight on b
	if !p.Remove(b) || p.Remove(b) {
		t.Fatal("Remove should succeed once")
	}
	if p.Admits(b) || !p.Admits(a) {
		t.Fatal("draining backend must not admit new requests")
	}
	if got := p.Reap(); len(got) != 0 {
		t.Fatalf("reaped %v while a request is in flight", got)
	}
	b.Release()
	if got := p.Reap(); len(got) != 1 || got[0].Backend != b || got[0].Forced != 0 {
		t.Fatalf("clean drain: %+v", got)
	}
	if len(p.Backends()) != 1 {
		t.Fatal("b should have left the pool")
	}
}

func TestDrainTimeoutForcesRemoval(t *testing.T) {
	clk := newFakeClock()
	a := NewBackend("a", 1)
	p := NewPool(PoolConfig{DrainTimeout: 5 * time.Second}, clk.now, a)
	a.Acquire()
	a.Acquire()
	p.Remove(a)
	clk.advance(5 * time.Second)
	if got := p.Reap(); len(got) != 1 || got[0].Forced != 2 {
		t.Fatalf("forced drain: %+v", got)
	}
}

func TestReAddingADrainingBackendRestartsSlowStart(t *testing.T) {
	clk := newFakeClock()
	a := NewBackend("a", 1)
	p := NewPool(PoolConfig{SlowStart: 10 * time.Second}, clk.now, a)
	p.Remove(a)
	p.Add(a)
	if !p.Admits(a) || p.SlowStartFactor(a) != 0.1 {
		t.Fatalf("rolled-back backend: admits %v factor %v", p.Admits(a), p.SlowStartFactor(a))
	}
}

func TestApplyIgnoresStaleVersions(t *testing.T) {
	clk := newFakeClock()
	a, b, c := NewBackend("a", 1), NewBackend("b", 1), NewBackend("c", 1)
	p := NewPool(PoolConfig{}, clk.now)
	if !p.Apply(1, []*Backend{a, b}) || !p.Apply(2, []*Backend{a, c}) {
		t.Fatal("newer versions must apply")
	}
	if p.Admits(b) || !p.Admits(c) {
		t.Fatal("version 2 removes b and adds c")
	}
	// Version 1 arrives late (reordered by the network): ignored.
	if p.Apply(1, []*Backend{a, b}) || p.Admits(b) || p.Version() != 2 {
		t.Fatal("a stale update brought b back")
	}
}
