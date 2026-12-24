// Unit tests for clock.go: the clocks.
//
// Author: Animesh Kumar Dubey

package crossregion

import (
	"testing"
	"time"
)

func TestClocks(t *testing.T) {
	c := NewManualClock(Epoch)
	c.Advance(time.Second)
	c.Advance(-time.Hour)
	c.Set(Epoch) // earlier: ignored
	if !c.Now().Equal(at(time.Second)) {
		t.Fatalf("manual clock at %v", c.Now())
	}
	c.Set(at(time.Minute))
	if !c.Now().Equal(at(time.Minute)) {
		t.Fatalf("manual clock at %v after Set", c.Now())
	}
	if clockOrReal(c) != Clock(c) {
		t.Fatal("a given clock is replaced")
	}
	if d := time.Since(clockOrReal(nil).Now()); d < 0 || d > time.Minute {
		t.Fatalf("the default clock is %v away from the wall clock", d)
	}
}
