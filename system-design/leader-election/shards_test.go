// Unit tests for shards.go: routing keys to Raft groups and rebalancing
// leaders by count and by load.
//
// Author: Animesh Kumar Dubey

package election

import (
	"fmt"
	"testing"
)

func newMulti(t *testing.T, groups int) *MultiRaft {
	t.Helper()
	m, err := NewMultiRaft([]int{1, 2, 3}, groups, ReplicationConfig(), NetConfig{MinDelay: 1, MaxDelay: 3}, 1)
	if err != nil {
		t.Fatal(err)
	}
	if !m.RunUntil(2000, m.AllHaveLeaders) {
		t.Fatal("not every group elected a leader")
	}
	return m
}

func TestMultiRaftRoutesKeysStablyAndEvenly(t *testing.T) {
	m := newMulti(t, 8)
	per := make([]int, 8)
	for i := 0; i < 8000; i++ {
		k := fmt.Sprint("user:", i)
		g := m.GroupOf(k)
		if g != m.GroupOf(k) {
			t.Fatal("routing is not stable")
		}
		per[g]++
	}
	for g, n := range per {
		if n < 800 || n > 1200 {
			t.Fatalf("group %d got %d of 8000 keys: %v", g, n, per)
		}
	}
	if _, err := NewMultiRaft([]int{1}, 0, ReplicationConfig(), NetConfig{}, 1); err == nil {
		t.Fatal("zero groups accepted")
	}
}

func TestMultiRaftWritesLandInTheirGroup(t *testing.T) {
	m := newMulti(t, 4)
	var ps []*Proposal
	for i := 0; i < 40; i++ {
		p, _, _, err := m.Propose(Command{Kind: "put", Key: fmt.Sprint("k", i), Value: "v"})
		if err != nil {
			t.Fatal(err)
		}
		ps = append(ps, p)
	}
	m.RunUntil(200, func() bool {
		for _, p := range ps {
			if d, _ := p.Result(); !d {
				return false
			}
		}
		return true
	})
	for i := 0; i < 40; i++ {
		k := fmt.Sprint("k", i)
		g := m.GroupOf(k)
		l, _, _ := m.Cluster(g).Leader()
		if m.Cluster(g).StateMachine(l)[k] != "v" {
			t.Fatalf("%s missing from group %d", k, g)
		}
	}
	total := 0
	for _, w := range m.Writes() {
		total += w
	}
	if total != 40 || m.Groups() != 4 {
		t.Fatal(m.Writes())
	}
}

func TestPlanByCountEvensLeaders(t *testing.T) {
	m := newMulti(t, 12)
	plan := m.PlanByCount()
	count := map[int]int{}
	for _, l := range plan {
		count[l]++
	}
	if count[1] != 4 || count[2] != 4 || count[3] != 4 {
		t.Fatalf("plan %v counts %v", plan, count)
	}
	m.Rebalance(plan)
	m.RunUntil(500, func() bool { return m.AllHaveLeaders() && equalInts(m.Leaders(), plan) })
	if c := m.LeaderCounts(); c[1] != 4 || c[2] != 4 || c[3] != 4 {
		t.Fatalf("after rebalance %v (plan %v, leaders %v)", c, plan, m.Leaders())
	}
}

func TestPlanByLoadIsolatesTheHotGroup(t *testing.T) {
	m := newMulti(t, 6)
	load := []int{100, 100, 100, 100, 100, 500}
	plan := m.PlanByLoad(load)
	nl := m.NodeLoad(plan, load)
	hot := plan[5]
	if nl[hot] != 500 {
		t.Fatalf("hot group shares its node: plan %v load %v", plan, nl)
	}
	for n, l := range nl {
		if n != hot && l > 300 {
			t.Fatalf("plan %v load %v", plan, nl)
		}
	}
}

func equalInts(a, b []int) bool {
	if len(a) != len(b) {
		return false
	}
	for i := range a {
		if a[i] != b[i] {
			return false
		}
	}
	return true
}

// With 4 groups on 3 nodes one node leads two. A plan once moved the spare
// group to the node with the lowest id although the counts were fine.
func TestPlanByCountMovesNothingWhenCountsAreEven(t *testing.T) {
	for seed := uint64(1); seed <= 20; seed++ {
		m, err := NewMultiRaft([]int{1, 2, 3}, 4, ReplicationConfig(), NetConfig{MinDelay: 1, MaxDelay: 3}, seed)
		if err != nil {
			t.Fatal(err)
		}
		m.RunUntil(2000, m.AllHaveLeaders)
		counts, moves := m.LeaderCounts(), 0
		for g, l := range m.PlanByCount() {
			if l != m.Leaders()[g] {
				moves++
			}
		}
		// The fewest possible: what the nodes lead beyond 2, 1 and 1.
		spare, want := 1, 0
		for _, k := range counts {
			if k > 1 && spare > 0 {
				k, spare = k-1, spare-1
			}
			want += max(k-1, 0)
		}
		if moves != want {
			t.Errorf("seed %d: counts %v, %d moves planned, %d needed", seed, counts, moves, want)
		}
	}
}
