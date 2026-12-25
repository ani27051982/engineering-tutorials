//go:build integration

// The property test and the stress test. The first plays random histories in
// virtual time, with every fault that the network and the machines know. The
// second lets real threads collide.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"errors"
	"fmt"
	"sync"
	"testing"
	"time"

	cells "tutorials/system-design/scalability/cell-based-architecture"
	"tutorials/system-design/scalability/cell-based-architecture/internal/sim"
)

// In every history, at every commit: at most one cell serves a customer. At
// the end: exactly one does, no move is left open, and every acknowledged
// order is there once and was confirmed once.
func TestPropertyOneOwnerAndEveryOrderOnce(t *testing.T) {
	const histories = 24
	var mu sync.Mutex
	var sum sim.ChaosResult
	sum.Faults = map[string]int{}
	t.Run("histories", func(t *testing.T) {
		for seed := uint64(1); seed <= histories; seed++ {
			t.Run(fmt.Sprint("seed ", seed), func(t *testing.T) {
				t.Parallel()
				r := sim.Chaos(sim.ChaosConfig{Seed: seed, Customers: 6, Time: 15 * time.Second, Dir: t.TempDir()})
				if !r.OK() || r.Open != 0 || r.StaleReads != 0 {
					t.Errorf("%+v", r)
				}
				mu.Lock()
				defer mu.Unlock()
				sum.Acked += r.Acked
				sum.Moves += r.Moves
				sum.Finished += r.Finished
				sum.CalledOff += r.CalledOff
				sum.TakenOver += r.TakenOver
				sum.MoverDeaths += r.MoverDeaths
				sum.Sleepers += r.Sleepers
				sum.Redirects += r.Redirects
				for k, n := range r.Faults {
					sum.Faults[k] += n
				}
			})
		}
	})
	// A property test that does not reach the dark corners proves nothing.
	if sum.Finished == 0 || sum.CalledOff == 0 || sum.TakenOver == 0 || sum.MoverDeaths == 0 || sum.Sleepers == 0 || sum.Redirects == 0 || len(sum.Faults) != 8 {
		t.Errorf("not everything was tried: %+v", sum)
	}
	t.Logf("%d histories: %d orders, %d moves (%d finished, %d called off, %d taken over), faults %v", histories, sum.Acked, sum.Moves, sum.Finished, sum.CalledOff, sum.TakenOver, sum.Faults)
}

// Many clients on real ports, while three movers push the same customers
// around and get in each other's way. Meant for the race detector.
func TestStressMovesUnderLoad(t *testing.T) {
	s := start(t, cells.Config{Cells: 3, Lease: 5 * time.Second, Safety: 10 * time.Millisecond, Sweep: 5 * time.Millisecond, Work: 2 * time.Millisecond,
		Router: cells.RouterConfig{Poll: 20 * time.Millisecond, Hold: 30 * time.Second}, Mover: cells.MoverConfig{Timeout: 10 * time.Second}})
	names := []string{"a", "b", "c", "d"}
	s.add(names...)
	s.Run()
	_, r1 := s.router("router-1")
	_, r2 := s.router("router-2")
	for _, c := range names {
		s.buy(c, r1.URL, r2.URL)
	}
	var wg sync.WaitGroup
	var mu sync.Mutex
	done := 0
	for i := 0; i < 3; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			mover := s.NewMover(fmt.Sprintf("mover-%d", i), cells.MoverConfig{Page: 50, Timeout: 10 * time.Second})
			for k := 0; k < 12; k++ {
				_, err := mover.Move(ctx, names[(i+k)%len(names)], fmt.Sprintf("cell-%d", 1+(i+2*k)%3))
				switch {
				case err == nil:
					mu.Lock()
					done++
					mu.Unlock()
				case !errors.Is(err, cells.ErrState) && !errors.Is(err, cells.ErrBadRequest) && !errors.Is(err, cells.ErrCalledOff):
					t.Errorf("%v", err)
				}
			}
		}()
	}
	wg.Wait()
	s.stop.Store(true)
	s.wg.Wait()
	if done == 0 {
		t.Error("no move went through")
	}
	s.verdict()
}
