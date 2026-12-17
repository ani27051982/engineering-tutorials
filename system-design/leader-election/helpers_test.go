// Unit tests for the leader-election package: helpers.
//
// Author: Animesh Kumar Dubey

package election

import (
	"math/rand/v2"
	"testing"
	"time"
)

var t0 = time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)

var five = []int{1, 2, 3, 4, 5}

// newTestCluster builds five nodes with the default timing on a network
// with 1-3 ticks of delay and the given loss rate.
func newTestCluster(t *testing.T, seed uint64, drop int) *Cluster {
	t.Helper()
	c, err := NewCluster(five, DefaultRaftConfig(), NetConfig{MinDelay: 1, MaxDelay: 3, DropPermille: drop}, seed)
	if err != nil {
		t.Fatal(err)
	}
	return c
}

// elect ticks until some node leads and returns it.
func elect(t *testing.T, c *Cluster) (id, term int) {
	t.Helper()
	if !c.RunUntil(1000, func() bool { _, _, ok := c.Leader(); return ok }) {
		t.Fatalf("no leader after 1000 ticks: %+v", c.Statuses())
	}
	id, term, _ = c.Leader()
	return id, term
}

// assertElectionSafety fails if any term had two leaders.
func assertElectionSafety(t *testing.T, c *Cluster) {
	t.Helper()
	for term, ls := range c.LeadersByTerm() {
		if len(ls) > 1 {
			t.Fatalf("term %d had leaders %v", term, ls)
		}
	}
	for _, e := range c.Events() {
		if e.Kind == "safety-violation" {
			t.Fatalf("safety violation recorded: %+v", e)
		}
	}
}

func newTestRand(seed uint64) *rand.Rand { return rand.New(rand.NewPCG(seed, 99)) }
