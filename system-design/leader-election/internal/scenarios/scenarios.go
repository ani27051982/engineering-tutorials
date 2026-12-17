// Package scenarios holds the deterministic experiments behind the
// regression golden files. The generator (cmd/golden) writes their output to
// tests/regression/golden, and the regression tests run them again and
// compare. Keeping the scripts in one place guarantees that the generator
// and the tests can never drift apart.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"time"

	election "tutorials/system-design/leader-election"
)

// Golden maps a golden-file name (without .json) to the value stored in it.
type Golden map[string]any

// All runs every scenario: the election examples here and the advanced
// ones in advanced.go.
func All() Golden {
	g := Golden{
		"bully":               Bully(),
		"raft_first_election": RaftFirstElection(),
		"raft_partition":      RaftPartition(),
		"raft_message_loss":   RaftMessageLoss(),
		"raft_timeout_spread": RaftTimeoutSpread(),
		"lease_fencing":       LeaseFencing(),
		"status_http":         StatusHTTP(),
	}
	for k, v := range Advanced() {
		g[k] = v
	}
	return g
}

// FiveNodes are the node IDs of every Raft and bully experiment.
var FiveNodes = []int{1, 2, 3, 4, 5}

// Net is the network of the Raft experiments: 1-3 ticks of delay (10-30 ms
// if a tick is 10 ms) and no random loss unless a scenario adds it.
var Net = election.NetConfig{MinDelay: 1, MaxDelay: 3}

// Seeds is how many seeds the statistical experiments average over.
const Seeds = 50

// Bully runs four bully elections on nodes 1-5: leader 5 crashes and node
// 2 notices; 5 recovers and bullies its way back; then the network splits
// into {1,2,3} and {4,5} and each side elects its own leader.
func Bully() map[string]any {
	b := election.NewBully(FiveNodes...)
	b.Fail(5)
	afterCrash := b.Elect(2)
	recovered := b.Recover(5)
	sideA := b.ElectWithin(1, []int{1, 2, 3})
	sideB := b.ElectWithin(4, []int{4, 5})
	summary := func(r election.BullyResult) map[string]any {
		return map[string]any{"leader": r.Leader, "messages": len(r.Messages), "timeouts": r.Timeouts}
	}
	return map[string]any{
		"nodes": FiveNodes,
		"crash_5_started_by_2": map[string]any{
			"leader": afterCrash.Leader, "timeouts": afterCrash.Timeouts, "messages": afterCrash.Messages,
		},
		"recover_5":            summary(recovered),
		"partition_side_123":   summary(sideA),
		"partition_side_45":    summary(sideB),
		"leaders_during_split": []int{sideA.Leader, sideB.Leader},
	}
}

// newCluster builds the standard five-node cluster.
func newCluster(cfg election.RaftConfig, net election.NetConfig, seed uint64) *election.Cluster {
	c, err := election.NewCluster(FiveNodes, cfg, net, seed)
	if err != nil {
		panic(err) // the scenarios use fixed, valid configurations
	}
	return c
}

// hasLeader is a RunUntil condition.
func hasLeader(c *election.Cluster) func() bool {
	return func() bool { _, _, ok := c.Leader(); return ok }
}

// RaftFirstElection elects a leader on a healthy network (seed 1), crashes
// it, records the re-election, then restarts the old leader.
func RaftFirstElection() map[string]any {
	c := newCluster(election.DefaultRaftConfig(), Net, 1)
	c.RunUntil(500, hasLeader(c))
	first, firstTerm, _ := c.Leader()
	firstTick := c.Now()
	firstEvents := c.Events()

	c.Run(20) // a few heartbeats of steady state
	c.Crash(first)
	crashTick := c.Now()
	c.RunUntil(500, hasLeader(c))
	second, secondTerm, _ := c.Leader()
	reelectTicks := c.Now() - crashTick
	afterCrash := c.Events()[len(firstEvents):]

	c.Restart(first)
	c.Run(30)
	return map[string]any{
		"seed":                   1,
		"config":                 election.DefaultRaftConfig(),
		"first_leader":           first,
		"first_term":             firstTerm,
		"first_leader_tick":      firstTick,
		"first_election_events":  firstEvents,
		"second_leader":          second,
		"second_term":            secondTerm,
		"reelection_ticks":       reelectTicks,
		"events_after_crash":     afterCrash,
		"statuses_after_restart": c.Statuses(),
		"leaders_by_term":        termKeys(c.LeadersByTerm()),
		"net":                    c.NetStats(),
	}
}

// termKeys turns a map keyed by term into one keyed by its decimal string,
// which is what JSON would do anyway, so the golden file reads the same.
func termKeys(m map[int][]int) map[string][]int {
	out := map[string][]int{}
	for t, v := range m {
		out[itoa(t)] = v
	}
	return out
}

func itoa(i int) string { return strconv.Itoa(i) }

// RaftPartition cuts the leader and one follower off from the other three,
// once with CheckQuorum (the stale leader steps down) and once without (it
// keeps believing it leads until the partition heals).
func RaftPartition() map[string]any {
	run := func(checkQuorum bool) map[string]any {
		cfg := election.DefaultRaftConfig()
		cfg.CheckQuorum = checkQuorum
		c := newCluster(cfg, Net, 1)
		c.RunUntil(500, hasLeader(c))
		c.Run(20)
		old, oldTerm, _ := c.Leader()
		buddy := old%len(FiveNodes) + 1
		var majority []int
		for _, id := range FiveNodes {
			if id != old && id != buddy {
				majority = append(majority, id)
			}
		}
		c.Partition([]int{old, buddy}, majority)
		c.Run(100)
		during := c.Leaders()
		statusesDuring := c.Statuses()
		c.Heal()
		c.RunUntil(300, func() bool {
			ls := c.Leaders()
			if len(ls) != 1 {
				return false
			}
			for _, s := range c.Statuses() {
				if s.Leader == 0 {
					return false
				}
			}
			return true
		})
		final, finalTerm, _ := c.Leader()
		return map[string]any{
			"check_quorum":          checkQuorum,
			"old_leader":            old,
			"old_term":              oldTerm,
			"minority":              []int{old, buddy},
			"majority":              majority,
			"leaders_during_split":  intKeys(during),
			"statuses_during_split": statusesDuring,
			"final_leader":          final,
			"final_term":            finalTerm,
			"leaders_by_term":       termKeys(c.LeadersByTerm()),
			"events":                c.Events(),
		}
	}
	return map[string]any{
		"with_check_quorum":    run(true),
		"without_check_quorum": run(false),
	}
}

func intKeys(m map[int]int) map[string]int {
	out := map[string]int{}
	for k, v := range m {
		out[itoa(k)] = v
	}
	return out
}

// RaftMessageLoss measures the first election over Seeds seeds at four
// random loss rates, then keeps each cluster running for 400 more ticks
// with the same loss and checks Election Safety the whole time.
func RaftMessageLoss() map[string]any {
	rows := []map[string]any{}
	for _, drop := range []int{0, 100, 300, 500} {
		totalTicks, maxTicks, totalTerms, elected, terms, violations := 0, 0, 0, 0, 0, 0
		for seed := uint64(1); seed <= Seeds; seed++ {
			c := newCluster(election.DefaultRaftConfig(), election.NetConfig{MinDelay: 1, MaxDelay: 3, DropPermille: drop}, seed)
			if c.RunUntil(2000, hasLeader(c)) {
				elected++
				_, t, _ := c.Leader()
				totalTerms += t
				totalTicks += c.Now()
				maxTicks = max(maxTicks, c.Now())
			}
			c.Run(400)
			for _, ls := range c.LeadersByTerm() {
				terms++
				if len(ls) > 1 {
					violations++
				}
			}
		}
		rows = append(rows, map[string]any{
			"drop_permille":                 drop,
			"seeds":                         Seeds,
			"elected":                       elected,
			"mean_ticks_to_leader_x10":      totalTicks * 10 / max(elected, 1),
			"max_ticks_to_leader":           maxTicks,
			"mean_term_of_first_leader_x10": totalTerms * 10 / max(elected, 1),
			"terms_won_over_all_seeds":      terms,
			"terms_with_two_leaders":        violations,
		})
	}
	return map[string]any{"election_timeout": "15-30 ticks", "heartbeat": 5, "rows": rows}
}

// RaftTimeoutSpread shows why the election timeout is randomized: with the
// same timeout on every node (spread 1) all five become candidates in the
// same tick, split the vote and do it again forever.
func RaftTimeoutSpread() map[string]any {
	rows := []map[string]any{}
	for _, spread := range []int{1, 2, 5, 15} {
		elected, totalTicks, totalTerms := 0, 0, 0
		for seed := uint64(1); seed <= Seeds; seed++ {
			cfg := election.DefaultRaftConfig()
			cfg.ElectionTimeoutMax = cfg.ElectionTimeoutMin + spread
			c := newCluster(cfg, Net, seed)
			if c.RunUntil(2000, hasLeader(c)) {
				elected++
				_, t, _ := c.Leader()
				totalTicks += c.Now()
				totalTerms += t
			}
		}
		rows = append(rows, map[string]any{
			"timeout_min":                   15,
			"timeout_max":                   15 + spread,
			"seeds":                         Seeds,
			"elected_within_2000_ticks":     elected,
			"mean_ticks_to_leader_x10":      totalTicks * 10 / max(elected, 1),
			"mean_term_of_first_leader_x10": totalTerms * 10 / max(elected, 1),
		})
	}
	return map[string]any{"rows": rows}
}

// LeaseStart is the fake clock's starting time in the lease scenarios.
var LeaseStart = time.Date(2025, 1, 1, 0, 0, 0, 0, time.UTC)

// LeaseTTL is the lease length in the lease scenarios.
const LeaseTTL = 10 * time.Second

// LeaseFencing replays one timeline against unfenced and fenced storage:
//
//	t=0s   A acquires the lease (token 1) and writes
//	t=5s   A renews (lease now ends at t=15s)
//	t=6s   A checks it is leader, decides to write, then pauses 15 s (GC)
//	t=16s  B finds the lease expired, acquires it (token 2) and writes
//	t=21s  A wakes and sends the write it decided on at t=6s
//	t=21s  A runs its loop again, finds it lost the lease, and stops leading
func LeaseFencing() map[string]any {
	run := func(store election.Storage) map[string]any {
		clock := election.NewFakeClock(LeaseStart)
		svc := election.NewLockService(clock)
		a := election.NewLeaseNode("A", svc, clock, LeaseTTL)
		b := election.NewLeaseNode("B", svc, clock, LeaseTTL)
		var timeline []map[string]any
		note := func(what string, err error) {
			e := ""
			if err != nil {
				e = err.Error()
			}
			holder, _ := svc.Current()
			timeline = append(timeline, map[string]any{
				"t_s": int(clock.Now().Sub(LeaseStart) / time.Second), "what": what, "error": e,
				"a_thinks_leader": a.IsLeader(), "b_thinks_leader": b.IsLeader(), "lock_holder": holder.Holder,
			})
		}
		a.Step()
		b.Step() // B campaigns too and loses
		note("A acquires token 1, B is refused", nil)
		note("A writes leader=A-1", a.Write(store, "leader", "A-1"))
		clock.Advance(5 * time.Second)
		a.Step()
		note("A renews", nil)
		clock.Advance(1 * time.Second)
		decided := a.IsLeader()
		note("A checks IsLeader, then pauses 15 s", nil)
		clock.Advance(10 * time.Second) // t=16s: A's lease ended at t=15s
		b.Step()
		note("B acquires token 2", nil)
		note("B writes leader=B-1", b.Write(store, "leader", "B-1"))
		clock.Advance(5 * time.Second) // t=21s: A wakes up
		var late error
		if decided {
			late = a.Write(store, "leader", "A-2 (late)")
		}
		note("A wakes and writes leader=A-2 (late)", late)
		a.Step()
		note("A steps: renew fails, acquire refused", nil)
		final, _ := store.Read("leader")
		return map[string]any{"timeline": timeline, "writes": store.Log(), "final_value": final,
			"a_token": a.Token(), "b_token": b.Token()}
	}
	return map[string]any{
		"ttl_s":    int(LeaseTTL / time.Second),
		"unfenced": run(election.NewUnfencedStorage()),
		"fenced":   run(election.NewFencedStorage()),
	}
}

// StatusHTTP asks every node of an elected Raft cluster, and both lease
// nodes, for GET /status through the real handlers (in memory, no
// sockets), and records the answers.
func StatusHTTP() map[string]any {
	c := newCluster(election.DefaultRaftConfig(), Net, 1)
	c.RunUntil(500, hasLeader(c))
	c.Run(10)
	raft := []map[string]any{}
	for _, id := range FiveNodes {
		raft = append(raft, record(election.RaftStatusHandler(c, id), "/status"))
	}
	raft = append(raft, record(election.RaftStatusHandler(c, 1), "/healthz"))
	raft = append(raft, record(election.RaftStatusHandler(c, 1), "/nope"))

	clock := election.NewFakeClock(LeaseStart)
	svc := election.NewLockService(clock)
	a := election.NewLeaseNode("A", svc, clock, LeaseTTL)
	b := election.NewLeaseNode("B", svc, clock, LeaseTTL)
	a.Step()
	b.Step()
	clock.Advance(4 * time.Second)
	lease := []map[string]any{
		record(election.LeaseStatusHandler(a), "/status"),
		record(election.LeaseStatusHandler(b), "/status"),
	}
	return map[string]any{"raft_tick": c.Now(), "raft": raft, "lease": lease}
}

// record sends one GET to h and returns the status code and body.
func record(h http.Handler, path string) map[string]any {
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, httptest.NewRequest("GET", path, nil))
	return map[string]any{
		"request":  "GET " + path,
		"status":   rec.Code,
		"response": strings.TrimSpace(rec.Body.String()),
	}
}
