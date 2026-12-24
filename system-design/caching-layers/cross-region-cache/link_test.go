// Unit tests for link.go: the circuit breaker on the link to the main region.
//
// Author: Animesh Kumar Dubey

package crossregion

import (
	"testing"
	"time"
)

func TestBreakerOpensTriesOncePerCoolDownAndCloses(t *testing.T) {
	l := NewLink(2, time.Second)
	l.Report(false, at(0))
	if !l.Allow(at(0)) || l.Open() {
		t.Fatal("open after one failure of two")
	}
	l.Report(true, at(0)) // a success in between starts the count again
	l.Report(false, at(0))
	l.Report(false, at(0))
	if !l.Open() || l.Allow(at(999*time.Millisecond)) || l.FastFails() != 1 {
		t.Fatal("two failures in a row must open the breaker")
	}
	if !l.Allow(at(time.Second)) || l.Allow(at(time.Second)) {
		t.Fatal("exactly one trial after the cool-down")
	}
	l.Report(false, at(1500*time.Millisecond))
	if l.Allow(at(2400 * time.Millisecond)) {
		t.Fatal("a failed trial starts a new cool-down")
	}
	if !l.Allow(at(2500 * time.Millisecond)) {
		t.Fatal("no second trial")
	}
	l.Report(true, at(2500*time.Millisecond))
	if l.Open() || !l.Allow(at(2500*time.Millisecond)) {
		t.Fatal("a good trial closes the breaker")
	}
}
