// Multi-Raft: one Raft group per key range on the same physical nodes,
// key routing, and leader rebalancing by count or by measured load.
//
// Author: Animesh Kumar Dubey

package election

import (
	"fmt"
	"hash/fnv"
	"sort"
)

// MultiRaft splits the key space into ranges and runs one Raft group per
// range on the same physical nodes, as CockroachDB (ranges), TiKV
// (regions) and YugabyteDB (tablets) do. One Raft group is limited by its
// leader: every write goes through one node. With many groups the leaders
// spread over all nodes, so write capacity grows with the number of nodes
// instead of being capped by one.
//
// Keys are routed by a 32-bit FNV-1a hash into G equal hash ranges.
// Hashing spreads sequential keys evenly; range partitioning on the raw
// key (which real systems use, for range scans) needs splits to avoid hot
// ranges. Either way a single hot key stays in one group: the fix for that
// is to keep that group's leader on a node with little else to do, which
// is what PlanByLoad does.
type MultiRaft struct {
	nodes  []int
	groups []*Cluster
	writes []int // proposals routed to each group
}

// NewMultiRaft creates groups Raft groups, each a Cluster on the same
// nodes, with seeds seed, seed+1, ... so their first elections differ.
func NewMultiRaft(nodes []int, groups int, cfg RaftConfig, net NetConfig, seed uint64) (*MultiRaft, error) {
	if groups < 1 {
		return nil, fmt.Errorf("election: need at least one group, got %d", groups)
	}
	m := &MultiRaft{nodes: append([]int(nil), nodes...), writes: make([]int, groups)}
	sort.Ints(m.nodes)
	for g := 0; g < groups; g++ {
		c, err := NewCluster(nodes, cfg, net, seed+uint64(g))
		if err != nil {
			return nil, err
		}
		m.groups = append(m.groups, c)
	}
	return m, nil
}

// Groups returns the number of groups.
func (m *MultiRaft) Groups() int { return len(m.groups) }

// Cluster returns group g.
func (m *MultiRaft) Cluster(g int) *Cluster { return m.groups[g] }

// GroupOf routes a key to its group: the hash range it falls in.
func (m *MultiRaft) GroupOf(key string) int {
	h := fnv.New32a()
	_, _ = h.Write([]byte(key))
	return int(uint64(h.Sum32()) * uint64(len(m.groups)) >> 32)
}

// Tick advances every group by one tick.
func (m *MultiRaft) Tick() {
	for _, c := range m.groups {
		c.Tick()
	}
}

// RunUntil ticks every group until cond holds or maxTicks pass.
func (m *MultiRaft) RunUntil(maxTicks int, cond func() bool) bool {
	for i := 0; i < maxTicks; i++ {
		m.Tick()
		if cond() {
			return true
		}
	}
	return false
}

// AllHaveLeaders reports whether every group has a leader that has
// committed an entry in its term (ready for writes and reads).
func (m *MultiRaft) AllHaveLeaders() bool {
	for _, c := range m.groups {
		if id, _, ok := c.Leader(); !ok || !c.Ready(id) {
			return false
		}
	}
	return true
}

// Propose routes a write to its group's leader.
func (m *MultiRaft) Propose(cmd Command) (p *Proposal, group, leader int, err error) {
	g := m.GroupOf(cmd.Key)
	c := m.groups[g]
	id, _, ok := c.Leader()
	if !ok {
		return nil, g, 0, NotLeaderError{}
	}
	p, err = c.Propose(id, cmd)
	if err == nil {
		m.writes[g]++
	}
	return p, g, id, err
}

// Writes returns how many writes each group accepted.
func (m *MultiRaft) Writes() []int { return append([]int(nil), m.writes...) }

// ResetWrites zeroes the per-group write counters.
func (m *MultiRaft) ResetWrites() { m.writes = make([]int, len(m.groups)) }

// Leaders returns the leader of each group (0 while it has none).
func (m *MultiRaft) Leaders() []int {
	out := make([]int, len(m.groups))
	for g, c := range m.groups {
		out[g], _, _ = c.Leader()
	}
	return out
}

// LeaderCounts returns how many groups each node leads.
func (m *MultiRaft) LeaderCounts() map[int]int {
	out := map[int]int{}
	for _, n := range m.nodes {
		out[n] = 0
	}
	for _, l := range m.Leaders() {
		if l != 0 {
			out[l]++
		}
	}
	return out
}

// NodeLoad adds up load per node for the given leaders (load[g] is group
// g's write count): a leader does the work of its group.
func (m *MultiRaft) NodeLoad(leaders, load []int) map[int]int {
	out := map[int]int{}
	for _, n := range m.nodes {
		out[n] = 0
	}
	for g, l := range leaders {
		if l != 0 {
			out[l] += load[g]
		}
	}
	return out
}

// PlanByCount returns a target leader per group so that every node leads
// the same number of groups (within one), moving as few leaders as
// possible. This is what etcd-style or PD-style balancers do by default.
func (m *MultiRaft) PlanByCount() []int {
	cur := m.Leaders()
	plan := append([]int(nil), cur...)
	counts := m.LeaderCounts()
	g := len(m.groups)
	k := len(m.nodes)
	// With g not divisible by k, some nodes lead one group more than others.
	// Those are the nodes that lead most now, so that they need not move it.
	byCount := append([]int(nil), m.nodes...)
	sort.SliceStable(byCount, func(a, b int) bool { return counts[byCount[a]] > counts[byCount[b]] })
	target := map[int]int{}
	for i, n := range byCount {
		target[n] = g / k
		if i < g%k {
			target[n]++
		}
	}
	// Nodes over their target give up their highest-numbered groups to
	// nodes under theirs, lowest ID first.
	for gi := g - 1; gi >= 0; gi-- {
		from := plan[gi]
		if from == 0 || counts[from] <= target[from] {
			continue
		}
		for _, to := range m.nodes {
			if counts[to] < target[to] {
				plan[gi] = to
				counts[from]--
				counts[to]++
				break
			}
		}
	}
	return plan
}

// PlanByLoad returns a target leader per group that evens out measured
// load (longest-processing-time-first: the busiest group goes to the
// least loaded node, then the next). A hot group ends up alone, or nearly,
// on one node. Ties keep the current leader, to avoid needless moves.
func (m *MultiRaft) PlanByLoad(load []int) []int {
	cur := m.Leaders()
	order := make([]int, len(m.groups))
	for i := range order {
		order[i] = i
	}
	sort.SliceStable(order, func(a, b int) bool { return load[order[a]] > load[order[b]] })
	assigned := map[int]int{}
	plan := make([]int, len(m.groups))
	for _, g := range order {
		best := 0
		for _, n := range m.nodes {
			if best == 0 || assigned[n] < assigned[best] || assigned[n] == assigned[best] && n == cur[g] {
				best = n
			}
		}
		plan[g] = best
		assigned[best] += load[g]
	}
	return plan
}

// Rebalance asks each group whose leader differs from plan to transfer
// leadership, and returns how many transfers it started. Run ticks
// afterwards for them to complete.
func (m *MultiRaft) Rebalance(plan []int) int {
	moves := 0
	for g, c := range m.groups {
		cur, _, ok := c.Leader()
		if !ok || plan[g] == 0 || plan[g] == cur {
			continue
		}
		if err := c.TransferLeadership(cur, plan[g]); err == nil {
			moves++
		}
	}
	return moves
}
