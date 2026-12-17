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
