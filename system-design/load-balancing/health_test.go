// Unit tests for health.go in the load-balancing package.
//
// Author: Animesh Kumar Dubey

package lb

import (
	"testing"
	"time"
)

// fakeClock is a manually advanced clock for deterministic tests.
type fakeClock struct{ t time.Time }

func (f *fakeClock) now() time.Time          { return f.t }
func (f *fakeClock) advance(d time.Duration) { f.t = f.t.Add(d) }

func newFakeClock() *fakeClock { return &fakeClock{t: time.Unix(1_700_000_000, 0)} }

func TestPassiveHealthEjectsAfterMaxFails(t *testing.T) {
	clk := newFakeClock()
	h := NewPassiveHealth(3, 10*time.Second, clk.now)
	b := NewBackend("a", 1)
	if h.Failure(b) || h.Failure(b) {
		t.Fatal("ejected too early")
	}
	if !h.Alive(b) {
		t.Fatal("should still be alive after 2 failures")
	}
	if !h.Failure(b) {
		t.Fatal("third failure should eject")
	}
	if h.Alive(b) {
		t.Fatal("should be ejected")
	}
	clk.advance(10 * time.Second)
	if !h.Alive(b) {
		t.Fatal("should be readmitted after the cooldown")
	}
}

func TestPassiveHealthSuccessResetsCount(t *testing.T) {
	h := NewPassiveHealth(2, time.Second, newFakeClock().now)
	b := NewBackend("a", 1)
	h.Failure(b)
	h.Success(b)
	if h.Failure(b) {
		t.Fatal("non-consecutive failures must not eject")
	}
}

func TestPassiveHealthProbationEjectsOnFirstFailure(t *testing.T) {
	clk := newFakeClock()
	h := NewPassiveHealth(3, 5*time.Second, clk.now)
	b := NewBackend("a", 1)
	h.Failure(b)
	h.Failure(b)
	h.Failure(b)
	clk.advance(5 * time.Second)
	if !h.Alive(b) {
		t.Fatal("expected probation")
	}
	if !h.Failure(b) {
		t.Fatal("a failure on probation should eject straight away")
	}
}

func TestPassiveHealthLateFailuresDoNotExtendEjection(t *testing.T) {
	clk := newFakeClock()
	h := NewPassiveHealth(1, 5*time.Second, clk.now)
	b := NewBackend("a", 1)
	h.Failure(b)
	clk.advance(4 * time.Second)
	h.Failure(b) // an in-flight request finishing late
	clk.advance(time.Second)
	if !h.Alive(b) {
		t.Fatal("ejection was extended by a late failure")
	}
}
