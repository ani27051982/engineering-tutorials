// Scenarios for the advanced half of the lesson: log replication and
// repair, PreVote, the four read paths, snapshots, membership changes,
// Multi-Raft leader balancing, metrics, and the load-test simulation.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"fmt"
	"math"
	"strings"

	election "tutorials/system-design/leader-election"
	"tutorials/system-design/leader-election/internal/sim"
)

// Advanced returns the golden values of the advanced scenarios.
func Advanced() Golden {
	return Golden{
		"raft_log_replication":      RaftLogReplication(),
		"raft_prevote":              RaftPreVote(),
		"raft_reads":                RaftReads(),
		"raft_snapshots_membership": RaftSnapshotsMembership(),
		"multi_raft":                MultiRaftBalance(),
		"metrics_http":              MetricsHTTP(),
		"load_test_simulation":      LoadTestSimulation(),
	}
}

// replCluster builds a cluster with ReplicationConfig.
func replCluster(ids []int, cfg election.RaftConfig, seed uint64) *election.Cluster {
	c, err := election.NewCluster(ids, cfg, Net, seed)
	if err != nil {
		panic(err)
	}
	return c
}

// ready is a RunUntil condition: a leader that has committed its no-op.
func ready(c *election.Cluster) func() bool {
	return func() bool {
		id, _, ok := c.Leader()
		return ok && c.Ready(id)
	}
}

func put(c *election.Cluster, key, value string) *election.Proposal {
	c.RunUntil(2000, ready(c))
	id, _, _ := c.Leader()
	p, err := c.Propose(id, election.Command{Kind: "put", Key: key, Value: value})
	if err != nil {
		panic(err)
	}
	c.Await(p, 500)
	return p
}

func settle(c *election.Cluster) {
	c.RunUntil(3000, func() bool {
		id, _, ok := c.Leader()
		if !ok {
			return false
		}
		want := c.Status(id).CommitIndex
		for _, s := range c.Statuses() {
			if s.Up && s.LastApplied != want {
				return false
			}
		}
		return true
	})
}

// logView is a log entry as the golden files show it.
func logView(es []election.Entry) []string {
	out := []string{}
	for _, e := range es {
		s := fmt.Sprintf("%d:t%d:%s", e.Index, e.Term, e.Cmd.Kind)
		if e.Cmd.Key != "" {
			s += " " + e.Cmd.Key + "=" + e.Cmd.Value
		}
		out = append(out, s)
	}
	return out
}

func proposalView(p *election.Proposal) map[string]any {
	done, err := p.Result()
	e := ""
	if err != nil {
		e = err.Error()
	}
	return map[string]any{"node": p.Node, "index": p.Index, "term": p.Term, "done": done, "error": e, "done_at": p.DoneAt()}
}

// RaftLogReplication shows the two halves of Raft's safety argument on
// five nodes (seed 1): a committed write survives two leader crashes, and
// a write accepted by a leader that was cut off (CheckQuorum off) never
// commits and is overwritten when it rejoins.
func RaftLogReplication() map[string]any {
	// Part 1: committed survives crashes.
	c := replCluster(FiveNodes, election.ReplicationConfig(), 1)
	p := put(c, "balance", "100")
	var rounds []map[string]any
	var crashed []int
	for round := 0; round < 2; round++ {
		l, t, _ := c.Leader()
		c.Crash(l)
		crashed = append(crashed, l)
		at := c.Now()
		c.RunUntil(2000, hasLeader(c))
		won := c.Now() - at
		c.RunUntil(2000, ready(c)) // its first entry has committed
		readyAfter := c.Now() - at
		nl, nt, _ := c.Leader()
		r := c.ReadNow(nl, "balance", election.ReadLinearizable, 200)
		rounds = append(rounds, map[string]any{"crashed_leader": l, "crashed_term": t, "new_leader": nl, "new_term": nt,
			"ticks_to_new_leader": won, "ticks_to_ready": readyAfter, "ticks_to_read": c.Now() - at, "linearizable_read": r.Value})
		put(c, fmt.Sprint("after-crash-", round), "ok")
	}
	for _, id := range crashed {
		c.Restart(id)
	}
	settle(c)
	same := true
	ref := c.StateMachine(1)
	for _, id := range FiveNodes {
		same = same && fmt.Sprint(c.StateMachine(id)) == fmt.Sprint(ref)
	}

	// Part 2: an uncommitted entry is overwritten.
	cfg := election.ReplicationConfig()
	cfg.CheckQuorum = false
	d := replCluster(FiveNodes, cfg, 1)
	put(d, "x", "committed")
	old, oldTerm, _ := d.Leader()
	d.Partition([]int{old})
	stale, _ := d.Propose(old, election.Command{Kind: "put", Key: "x", Value: "never-committed"})
	d.Run(300)
	staleBefore := proposalView(stale)
	oldLogDuring := logView(d.LogEntries(old))
	nl, nt, _ := d.Leader()
	fresh, _ := d.Propose(nl, election.Command{Kind: "put", Key: "x", Value: "fresh"})
	d.Await(fresh, 200)
	newLogDuring := logView(d.LogEntries(nl))
	d.Heal()
	settle(d)
	var repair []election.Event
	for _, e := range d.Events() {
		if e.Kind == "truncate" || (e.Kind == "step-down" && e.Node == old) {
			repair = append(repair, e)
		}
	}
	return map[string]any{
		"committed_survives": map[string]any{
			"first_write":           proposalView(p),
			"crash_rounds":          rounds,
			"restarted":             crashed,
			"state_machine":         ref,
			"identical_on_all_five": same,
			"statuses":              c.Statuses(),
		},
		"uncommitted_overwritten": map[string]any{
			"old_leader":               old,
			"old_term":                 oldTerm,
			"stale_proposal_while_cut": staleBefore,
			"old_leader_log_while_cut": oldLogDuring,
			"new_leader":               nl,
			"new_term":                 nt,
			"new_leader_log":           newLogDuring,
			"stale_proposal_after":     proposalView(stale),
			"fresh_proposal":           proposalView(fresh),
			"old_leader_log_after":     logView(d.LogEntries(old)),
			"x_on_old_leader_after":    d.StateMachine(old)["x"],
			"repair_events":            repair,
		},
	}
}

// RaftPreVote isolates one follower for 300 ticks and heals, with and
// without PreVote.
func RaftPreVote() map[string]any {
	run := func(preVote bool) map[string]any {
		cfg := election.ReplicationConfig()
		cfg.PreVote = preVote
		c := replCluster(FiveNodes, cfg, 1)
		put(c, "x", "1")
		l, t, _ := c.Leader()
		f := l%5 + 1
		c.Partition([]int{f})
		c.Run(300)
		isolated := c.Status(f)
		healAt := c.Now()
		c.Heal()
		c.Run(200)
		l2, t2, _ := c.Leader()
		elections := 0
		for _, e := range c.Events() {
			if e.Kind == "leader" && e.Tick > healAt {
				elections++
			}
		}
		return map[string]any{"pre_vote": preVote, "leader_before": l, "term_before": t, "isolated": f,
			"isolated_term_after_300_ticks": isolated.Term, "isolated_role": isolated.Role,
			"leader_after_heal": l2, "term_after_heal": t2, "elections_after_heal": elections,
			"counters_of_isolated": c.Counters(f)}
	}
	return map[string]any{"without_prevote": run(false), "with_prevote": run(true)}
}

// RaftReads runs the four read paths through the three situations where
// they differ, and records whether each answer was stale: the newest
// committed value at the time of the read is given next to it.
func RaftReads() map[string]any {
	row := func(situation string, r election.ReadResult, latest string) map[string]any {
		return map[string]any{"situation": situation, "node": r.Node, "mode": r.Mode, "value": r.Value, "error": r.Err,
			"latest_committed": latest, "stale": r.Err == "" && r.Value != latest, "tick": r.Tick}
	}
	var rows []map[string]any

	// 1. A follower cut off from a healthy majority.
	c := replCluster(FiveNodes, election.ReplicationConfig(), 1)
	put(c, "x", "1")
	settle(c)
	l, _, _ := c.Leader()
	f := l%5 + 1
	c.Partition([]int{f})
	put(c, "x", "2")
	rows = append(rows, row("follower cut off, majority wrote x=2", c.ReadNow(f, "x", election.ReadFollower, 0), "2"))
	rows = append(rows, row("follower cut off, majority wrote x=2", c.ReadNow(l, "x", election.ReadLinearizable, 100), "2"))

	// 2. A deposed leader that does not know it (CheckQuorum off).
	cfg := election.ReplicationConfig()
	cfg.CheckQuorum = false
	d := replCluster(FiveNodes, cfg, 1)
	put(d, "x", "1")
	old, _, _ := d.Leader()
	d.Partition([]int{old})
	d.Run(200)
	nl, _, _ := d.Leader()
	p, _ := d.Propose(nl, election.Command{Kind: "put", Key: "x", Value: "2"})
	d.Await(p, 100)
	for _, m := range []election.ReadMode{election.ReadLeaderLocal, election.ReadLease, election.ReadLinearizable} {
		rows = append(rows, row("old leader cut off, unaware (no CheckQuorum); new leader wrote x=2", d.ReadNow(old, "x", m, 100), "2"))
	}

	// 3. The lease race: a follower that missed heartbeats times out
	// while the old leader's lease still runs.
	race := func(preVote bool) []map[string]any {
		cfg := election.ReplicationConfig()
		cfg.PreVote = preVote
		cfg.ElectionTimeoutMin, cfg.ElectionTimeoutMax = 30, 60
		c, _ := election.NewCluster(FiveNodes, cfg, election.NetConfig{MinDelay: 1, MaxDelay: 1}, 1)
		put(c, "x", "1")
		settle(c)
		old, _, _ := c.Leader()
		f := old%5 + 1
		c.Partition([]int{f})
		c.RunUntil(200, func() bool { return c.Now() >= c.ElectionDeadline(f)-5 })
		var rest []int
		for _, id := range FiveNodes {
			if id != old {
				rest = append(rest, id)
			}
		}
		c.Partition([]int{old}, rest)
		latest := "1"
		c.RunUntil(12, func() bool {
			if id, _, ok := c.Leader(); ok && id != old {
				if p, err := c.Propose(id, election.Command{Kind: "put", Key: "x", Value: "2"}); err == nil {
					c.RunUntil(6, func() bool { d, _ := p.Result(); return d })
					if d, err := p.Result(); d && err == nil {
						latest = "2"
					}
				}
			}
			return latest == "2"
		})
		name := "lease race without PreVote: follower " + fmt.Sprint(f) + " elected while the old leader's lease runs"
		if preVote {
			name = "lease race with PreVote: the same timing, voters refuse while they hear the old leader"
		}
		return []map[string]any{row(name, c.ReadNow(old, "x", election.ReadLease, 0), latest)}
	}
	rows = append(rows, race(false)...)
	rows = append(rows, race(true)...)
	stale := map[string]int{}
	for _, r := range rows {
		if r["stale"].(bool) {
			stale[string(r["mode"].(election.ReadMode))]++
		}
	}
	return map[string]any{"rows": rows, "stale_answers_by_mode": stale}
}

// RaftSnapshotsMembership compacts the log every 50 entries while a
// follower is down, brings it back (it needs a snapshot), then grows a
// three-node cluster to five one node at a time and removes the leader.
func RaftSnapshotsMembership() map[string]any {
	cfg := election.ReplicationConfig()
	cfg.SnapshotEvery = 50
	c := replCluster(FiveNodes, cfg, 3)
	c.RunUntil(2000, ready(c))
	l, _, _ := c.Leader()
	slow := l%5 + 1
	c.Crash(slow)
	for i := 0; i < 230; i++ {
		put(c, fmt.Sprint("k", i%40), fmt.Sprint(i))
	}
	beforeRestart := c.Status(l)
	logLen := len(c.LogEntries(l))
	c.Restart(slow)
	settle(c)
	var snapEvents []election.Event
	for _, e := range c.Events() {
		if e.Kind == "install-snapshot" || (e.Kind == "snapshot" && e.Node == l) {
			snapEvents = append(snapEvents, e)
		}
	}
	snap := map[string]any{"snapshot_every": 50, "writes": 230, "leader": l, "leader_status": beforeRestart,
		"leader_log_entries_kept": logLen, "slow_follower": slow, "slow_follower_after": c.Status(slow),
		"keys_on_slow_follower": len(c.StateMachine(slow)), "events": snapEvents,
		"leader_counters": c.Counters(l)}

	m := replCluster([]int{1, 2, 3}, election.ReplicationConfig(), 1)
	put(m, "a", "1")
	var steps []map[string]any
	for _, id := range []int{4, 5} {
		p, err := m.AddServer(id)
		_, second := m.AddServer(id + 10)
		m.Await(p, 300)
		put(m, fmt.Sprint("after-add-", id), "ok")
		settle(m)
		e := ""
		if err != nil {
			e = err.Error()
		}
		steps = append(steps, map[string]any{"change": fmt.Sprint("add ", id), "error": e,
			"second_change_while_pending": second.Error(), "members": m.Members(1),
			"keys_on_new_node": len(m.StateMachine(id))})
	}
	leader, term, _ := m.Leader()
	p, _ := m.RemoveServer(leader)
	m.Await(p, 300)
	m.Crash(leader)
	m.RunUntil(2000, ready(m))
	nl, nt, _ := m.Leader()
	put(m, "after-remove", "ok")
	steps = append(steps, map[string]any{"change": fmt.Sprint("remove leader ", leader), "old_term": term,
		"new_leader": nl, "new_term": nt, "members": m.Members(nl)})
	return map[string]any{"snapshots": snap, "membership": steps}
}

// MultiRaftBalance runs 12 Raft groups on 3 nodes and sends the same
// write stream three times: with the leaders the first elections left,
// after balancing leader counts, and after balancing measured load. 30% of
// writes go to one hot key.
func MultiRaftBalance() map[string]any {
	m, err := election.NewMultiRaft([]int{1, 2, 3}, 12, election.ReplicationConfig(), Net, 1)
	if err != nil {
		panic(err)
	}
	m.RunUntil(3000, m.AllHaveLeaders)
	const writes = 3000
	phase := func(name string) map[string]any {
		m.ResetWrites()
		rngState := uint64(12345)
		next := func() uint64 { // xorshift: the same stream in every phase
			rngState ^= rngState << 13
			rngState ^= rngState >> 7
			rngState ^= rngState << 17
			return rngState
		}
		leaders := m.Leaders()
		var ps []*election.Proposal
		failed := 0
		for i := 0; i < writes; i++ {
			key := "hot"
			if next()%10 >= 3 {
				key = fmt.Sprint("user:", next()%1000)
			}
			p, _, _, err := m.Propose(election.Command{Kind: "put", Key: key, Value: fmt.Sprint(i)})
			if err != nil {
				failed++
			} else {
				ps = append(ps, p)
			}
			m.Tick()
		}
		m.RunUntil(500, func() bool {
			for _, p := range ps {
				if d, _ := p.Result(); !d {
					return false
				}
			}
			return true
		})
		load := m.Writes()
		nodeLoad := m.NodeLoad(leaders, load)
		maxShare := 0.0
		for _, v := range nodeLoad {
			maxShare = max(maxShare, float64(v)/writes)
		}
		return map[string]any{"phase": name, "leaders": leaders, "leader_counts": m.LeaderCounts(),
			"writes_per_group": load, "writes_per_node": nodeLoad, "busiest_node_share": math.Round(maxShare*1000) / 1000,
			"failed": failed, "hot_group": m.GroupOf("hot")}
	}
	transfer := func(plan []int) (int, int) {
		moves := m.Rebalance(plan)
		start := m.Cluster(0).Now()
		m.RunUntil(1000, func() bool { return m.AllHaveLeaders() && fmt.Sprint(m.Leaders()) == fmt.Sprint(plan) })
		return moves, m.Cluster(0).Now() - start
	}
	initial := phase("initial (as elected)")
	countPlan := m.PlanByCount()
	cMoves, cTicks := transfer(countPlan)
	byCount := phase("balanced by leader count")
	byCount["transfers"], byCount["ticks_to_transfer"] = cMoves, cTicks
	loadPlan := m.PlanByLoad(byCount["writes_per_group"].([]int))
	lMoves, lTicks := transfer(loadPlan)
	byLoad := phase("balanced by measured load")
	byLoad["transfers"], byLoad["ticks_to_transfer"] = lMoves, lTicks
	return map[string]any{"nodes": 3, "groups": 12, "writes_per_phase": writes, "hot_key_share": 0.3,
		"phases": []map[string]any{initial, byCount, byLoad}}
}

// MetricsHTTP scrapes GET /metrics of the leader and one follower of a
// replicated cluster after 20 writes (through the real handler, in
// memory). Histogram buckets are left out to keep the file readable.
func MetricsHTTP() map[string]any {
	c := replCluster(FiveNodes, election.ReplicationConfig(), 1)
	for i := 0; i < 20; i++ {
		put(c, fmt.Sprint("k", i), "v")
	}
	settle(c)
	l, _, _ := c.Leader()
	out := map[string]any{"leader": l}
	for _, id := range []int{l, l%5 + 1} {
		rec := record(election.RaftStatusHandler(c, id), "/metrics")
		var lines []string
		for _, line := range strings.Split(rec["response"].(string), "\n") {
			if !strings.HasPrefix(line, "#") && !strings.Contains(line, "_bucket{") {
				lines = append(lines, line)
			}
		}
		out[fmt.Sprint("node_", id)] = lines
	}
	return out
}

// LoadTestSimulation is the deterministic half of make load-test.
func LoadTestSimulation() map[string]any {
	cfgs := sim.Configs()
	return map[string]any{"configs": cfgs, "results": sim.RunAll(cfgs), "raft": sim.RaftTiming(),
		"client": map[string]int{"attempt_timeout_ms": sim.AttemptTimeout, "deadline_ms": sim.Deadline,
			"backoff_base_ms": sim.BackoffBase, "backoff_cap_ms": sim.BackoffCap}}
}
