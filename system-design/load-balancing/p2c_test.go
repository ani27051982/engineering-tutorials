// Unit tests for p2c.go in the load-balancing package.
//
// Author: Animesh Kumar Dubey

package lb

import (
	"errors"
	"math/rand/v2"
	"testing"
)

func TestP2CNeverPicksTheBusierOfTwo(t *testing.T) {
	// With two backends, both are always sampled, so P2C must always
	// return the idle one.
	bs := pool(2)
	for i := 0; i < 5; i++ {
		bs[0].Acquire()
	}
	s := NewPowerOfTwoChoices(rand.New(rand.NewPCG(7, 7)), bs...)
	for i := 0; i < 50; i++ {
		if b, _ := s.Pick("", nil); b.Name != "b" {
			t.Fatalf("pick %d went to the busy backend", i)
		}
	}
}

func TestP2CAvoidsTheHotBackend(t *testing.T) {
	bs := pool(5)
	for i := 0; i < 100; i++ {
		bs[2].Acquire() // "c" is overloaded
	}
	s := NewPowerOfTwoChoices(rand.New(rand.NewPCG(42, 0)), bs...)
	for _, n := range picks(t, s, 500, "", nil) {
		if n == "c" {
			// c can only win if it is sampled with itself, which the
			// distinct-pair draw prevents.
			t.Fatal("picked the overloaded backend")
		}
	}
}

func TestP2CIsDeterministicForASeed(t *testing.T) {
	a := picks(t, NewPowerOfTwoChoices(rand.New(rand.NewPCG(3, 4)), pool(4)...), 20, "", nil)
	b := picks(t, NewPowerOfTwoChoices(rand.New(rand.NewPCG(3, 4)), pool(4)...), 20, "", nil)
	if !equal(a, b) {
		t.Fatalf("same seed, different picks: %v vs %v", a, b)
	}
}

func TestP2COneOrNoneAlive(t *testing.T) {
	s := NewPowerOfTwoChoices(nil, pool(3)...)
	if b, _ := s.Pick("", except("a", "b")); b.Name != "c" {
		t.Fatalf("got %s", b.Name)
	}
	if _, err := s.Pick("", noneAlive); !errors.Is(err, ErrNoBackend) {
		t.Fatalf("got %v", err)
	}
}
