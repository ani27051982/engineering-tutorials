// Unit tests for outlier.go: consecutive-failure ejection, growing
// ejection time, the max-ejection cap and panic mode.
//
// Author: Animesh Kumar Dubey

package breaker

import (
	"fmt"
	"testing"
	"time"
)

func TestEjectsAfterConsecutiveFailuresAndReturns(t *testing.T) {
	clock := NewManualClock(Epoch)
	o := NewOutlierEjector(OutlierConfig{Consecutive5xx: 3, BaseEjection: 10 * time.Second, MaxEjection: 25 * time.Second, MaxEjectionPercent: 50},
		clock, "a", "b", "c", "d")
	o.Record("a", false)
	o.Record("a", false)
	o.Record("a", true) // a success resets the streak
	o.Record("a", false)
	o.Record("a", false)
	if len(o.Ejected()) != 0 {
		t.Fatal("ejected too early")
	}
	if !o.Record("a", false) {
		t.Fatal("third failure in a row should eject")
	}
	for i := 0; i < 12; i++ {
		if o.Pick() == "a" {
			t.Fatal("picked an ejected host")
		}
	}
	clock.Advance(10 * time.Second)
	if len(o.Ejected()) != 0 {
		t.Fatal("a should be back after 10 s")
	}
	for i := 0; i < 3; i++ {
		o.Record("a", false)
	}
	clock.Advance(19 * time.Second)
	if fmt.Sprint(o.Ejected()) != "[a]" {
		t.Fatal("second ejection lasts 20 s")
	}
	clock.Advance(time.Second)
	for j := 0; j < 2; j++ {
		for i := 0; i < 3; i++ {
			o.Record("a", false)
		}
		clock.Advance(25 * time.Second)
	}
	if o.Ejections() != 4 {
		t.Fatalf("ejections %d", o.Ejections())
	}
}

func TestMaxEjectionPercentAndPanicMode(t *testing.T) {
	clock := NewManualClock(Epoch)
	o := NewOutlierEjector(OutlierConfig{Consecutive5xx: 1, BaseEjection: time.Minute, MaxEjectionPercent: 50}, clock, "a", "b", "c", "d")
	for _, h := range []string{"a", "b", "c", "d"} {
		o.Record(h, false)
	}
	if fmt.Sprint(o.Ejected()) != "[a b]" {
		t.Fatalf("at most half of the pool may be ejected: %v", o.Ejected())
	}
	if o.Record("zzz", false) {
		t.Fatal("unknown host")
	}
	all := NewOutlierEjector(OutlierConfig{Consecutive5xx: 1, BaseEjection: time.Minute, MaxEjectionPercent: 100}, clock, "x", "y")
	all.Record("x", false)
	all.Record("y", false)
	if h := all.Pick(); h != "x" && h != "y" {
		t.Fatal("panic mode must still return a host")
	}
}

func TestDefaultOutlierConfigFollowsEnvoy(t *testing.T) {
	c := DefaultOutlierConfig()
	if c.Consecutive5xx != 5 || c.BaseEjection != 30*time.Second || c.MaxEjection != 300*time.Second {
		t.Fatalf("%+v", c)
	}
}

// A host that was fine for a long time after its last ejection starts again
// near the base ejection time.
func TestEjectionTimeShrinksWhileTheHostStaysInRotation(t *testing.T) {
	clock := NewManualClock(Epoch)
	o := NewOutlierEjector(OutlierConfig{Consecutive5xx: 1, BaseEjection: 10 * time.Second, MaxEjectionPercent: 50}, clock, "a", "b")
	eject := func() time.Duration {
		if !o.Record("a", false) {
			t.Fatal("not ejected")
		}
		for d := time.Duration(0); ; d += time.Second {
			if len(o.Ejected()) == 0 {
				return d
			}
			clock.Advance(time.Second)
		}
	}
	if a, b, c := eject(), eject(), eject(); a != 10*time.Second || b != 20*time.Second || c != 30*time.Second {
		t.Fatalf("in a row: %s %s %s", a, b, c)
	}
	clock.Advance(20 * time.Second) // two base periods in rotation: 3 becomes 1
	if d := eject(); d != 20*time.Second {
		t.Fatalf("after 20 s in rotation: %s, want 20 s", d)
	}
	clock.Advance(30 * 24 * time.Hour)
	if d := eject(); d != 10*time.Second {
		t.Fatalf("after a month in rotation: %s, want the base 10 s", d)
	}
}

func TestSmallAndEmptyPools(t *testing.T) {
	clock := NewManualClock(Epoch)
	cfg := OutlierConfig{Consecutive5xx: 1, BaseEjection: time.Minute, MaxEjectionPercent: 50}
	if h := NewOutlierEjector(cfg, clock).Pick(); h != "" {
		t.Fatalf("empty pool picked %q", h)
	}
	one := NewOutlierEjector(cfg, clock, "only")
	if !one.Record("only", false) || one.Pick() != "only" {
		t.Fatal("one host may always be ejected, and panic mode still picks it")
	}
}
