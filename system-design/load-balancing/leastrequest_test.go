// Unit tests for leastrequest.go.
//
// Author: Animesh Kumar Dubey

package lb

import (
	"math/rand/v2"
	"testing"
	"time"
)

func TestLeastRequestNeverPicksDrainingBackends(t *testing.T) {
	bs := pool(3)
	p := NewPool(PoolConfig{}, nil, bs...)
	p.Remove(bs[1])
	s := NewLeastRequest(p, 2, rand.New(rand.NewPCG(1, 1)))
	for i := 0; i < 300; i++ {
		if b, _ := s.Pick("", nil); b == bs[1] {
			t.Fatal("picked a draining backend")
		}
	}
	p.Remove(bs[0])
	p.Remove(bs[2])
	if _, err := s.Pick("", nil); err != ErrNoBackend {
		t.Fatalf("all draining: %v", err)
	}
}

func TestLeastRequestPrefersLessLoaded(t *testing.T) {
	bs := pool(4)
	for i := 0; i < 5; i++ {
		bs[0].Acquire()
	}
	s := NewLeastRequest(NewPool(PoolConfig{}, nil, bs...), 2, rand.New(rand.NewPCG(2, 2)))
	for i := 0; i < 500; i++ {
		if b, _ := s.Pick("", nil); b == bs[0] {
			t.Fatal("the busiest backend can never win a sample of two distinct backends")
		}
	}
}

func TestLeastRequestSlowStartGetsATrickle(t *testing.T) {
	clk := newFakeClock()
	warm := pool(3)
	p := NewPool(PoolConfig{SlowStart: 30 * time.Second}, clk.now, warm...)
	d := NewBackend("d", 1)
	p.Add(d)
	s := NewLeastRequest(p, 2, rand.New(rand.NewPCG(3, 3)))
	share := func() float64 {
		var held []*Backend
		won := 0
		for i := 0; i < 400; i++ {
			b, _ := s.Pick("", nil)
			b.Acquire()
			held = append(held, b)
			if b == d {
				won++
			}
		}
		for _, b := range held {
			b.Release()
		}
		return float64(won) / 400
	}
	early := share()
	clk.advance(30 * time.Second)
	late := share()
	if early > 0.06 || late < 0.2 {
		t.Fatalf("new backend share: %.3f at start (want small), %.3f after the window (want about 0.25)", early, late)
	}
}
