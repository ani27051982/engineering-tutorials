//go:build regression

// Package regression holds the golden-file tests and the named bug
// regressions for the leader-election lesson. Run with
//
//	go test -tags regression ./tests/regression/
//
// Author: Animesh Kumar Dubey
package regression

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"reflect"
	"testing"
	"time"

	election "tutorials/system-design/leader-election"
	"tutorials/system-design/leader-election/internal/scenarios"
)

// TestGoldenFiles re-runs every scenario and compares with the committed
// JSON. A failure means behaviour changed; if that was intended, run
// `make golden` and review the diff.
func TestGoldenFiles(t *testing.T) {
	for name, value := range scenarios.All() {
		t.Run(name, func(t *testing.T) {
			raw, err := os.ReadFile(filepath.Join("golden", name+".json"))
			if err != nil {
				t.Fatalf("missing golden file (run `make golden`): %v", err)
			}
			var want, got any
			if err := json.Unmarshal(raw, &want); err != nil {
				t.Fatal(err)
			}
			// Round-trip through JSON so both sides use the same types.
			data, _ := json.Marshal(value)
			_ = json.Unmarshal(data, &got)
			if !reflect.DeepEqual(want, got) {
				t.Fatalf("golden mismatch\nwant %s\ngot  %s", raw, data)
			}
		})
	}
}

func cluster(t *testing.T, cfg election.RaftConfig, drop int, seed uint64) *election.Cluster {
	t.Helper()
	c, err := election.NewCluster(scenarios.FiveNodes, cfg, election.NetConfig{MinDelay: 1, MaxDelay: 3, DropPermille: drop}, seed)
	if err != nil {
		t.Fatal(err)
	}
	return c
}

func hasLeader(c *election.Cluster) func() bool {
	return func() bool { _, _, ok := c.Leader(); return ok }
}

// Bug: a leader that stepped down on seeing a higher term kept its old
// election deadline, which had passed long ago (leaders never look at it),
// so it became a candidate in the very same tick and fought the node that
// had just deposed it, bumping the term again.
func TestRegression_DeposedLeaderDoesNotCampaignInTheSameTick(t *testing.T) {
	cfg := election.DefaultRaftConfig()
	for seed := uint64(1); seed <= 20; seed++ {
		c := cluster(t, cfg, 0, seed)
		c.RunUntil(500, hasLeader(c))
		old, _, _ := c.Leader()
		c.Partition([]int{old, old%5 + 1})
		c.Run(150) // the minority follower inflates its term meanwhile
		c.Heal()
		c.Run(200)
		leaderSince := map[int]bool{}
		stepDown := map[int]int{}
		for _, e := range c.Events() {
			switch e.Kind {
			case "leader":
				leaderSince[e.Node] = true
			case "step-down":
				if leaderSince[e.Node] {
					stepDown[e.Node] = e.Tick
					leaderSince[e.Node] = false
				}
			case "candidate":
				if at, ok := stepDown[e.Node]; ok && e.Tick-at < cfg.ElectionTimeoutMin {
					t.Fatalf("seed %d: node %d stepped down at %d and campaigned at %d", seed, e.Node, at, e.Tick)
				}
			}
		}
	}
}

// Bug: Restart cleared votedFor together with the volatile state. A node
// that had voted in term T could then vote again in term T after a crash,
// and two candidates could both collect a majority in one term.
func TestRegression_VoteSurvivesACrash(t *testing.T) {
	c := cluster(t, election.DefaultRaftConfig(), 0, 1)
	c.RunUntil(500, hasLeader(c))
	leader, term, _ := c.Leader()
	f := leader%5 + 1
	c.Crash(f)
	c.Restart(f)
	if s := c.Status(f); s.Term != term || s.VotedFor != leader {
		t.Fatalf("restart lost persistent state: %+v", s)
	}
}

// Bug: every node drew its election timeout from a generator with the same
// seed, so all five timed out in the same tick, each voted for itself and
// the cluster split the vote in every term forever.
func TestRegression_NodesDrawDifferentElectionTimeouts(t *testing.T) {
	firstTerm := 0
	for seed := uint64(1); seed <= 20; seed++ {
		c := cluster(t, election.DefaultRaftConfig(), 0, seed)
		if !c.RunUntil(500, hasLeader(c)) {
			t.Fatalf("seed %d: no leader", seed)
		}
		if _, term, _ := c.Leader(); term == 1 {
			firstTerm++
		}
	}
	if firstTerm < 15 {
		t.Fatalf("only %d of 20 clusters elected in term 1", firstTerm)
	}
}

// Bug: followers accepted heartbeats without comparing terms, so a healed
// stale leader (no CheckQuorum) pulled followers back under its old term
// and the cluster had two leaders that both believed they were current.
func TestRegression_StaleLeaderHeartbeatsAreRefused(t *testing.T) {
	// Which side speaks first after the heal depends on when it comes, so
	// try every position within two heartbeat intervals.
	for wait := 0; wait < 10; wait++ {
		cfg := election.DefaultRaftConfig()
		cfg.CheckQuorum = false
		c := cluster(t, cfg, 0, 1)
		c.RunUntil(500, hasLeader(c))
		old, _, _ := c.Leader()
		c.Partition([]int{old})
		c.Run(100 + wait)
		newLeader, newTerm, _ := c.Leader()
		c.Heal()
		for i := 0; i < 50; i++ {
			c.Tick()
			// Looking only at the end would miss the bug: the new leader's
			// next heartbeat hides it.
			for _, s := range c.Statuses() {
				if s.Term == newTerm && s.Leader == old {
					t.Fatalf("tick %d: node %d follows the old leader %d in the new term %d", c.Now(), s.ID, old, newTerm)
				}
			}
		}
		for _, s := range c.Statuses() {
			if s.Term != newTerm || s.Leader != newLeader {
				t.Fatalf("node %d follows %d in term %d, want %d in %d", s.ID, s.Leader, s.Term, newLeader, newTerm)
			}
		}
	}
}

// Bug: CheckQuorum ran from the moment of election, before any follower
// could have acknowledged a heartbeat, so every new leader stepped down at
// once and the cluster never settled.
func TestRegression_CheckQuorumDoesNotDeposeAFreshLeader(t *testing.T) {
	c := cluster(t, election.DefaultRaftConfig(), 0, 2)
	c.RunUntil(500, hasLeader(c))
	id, term, _ := c.Leader()
	c.Run(300)
	if id2, term2, ok := c.Leader(); !ok || id2 != id || term2 != term {
		t.Fatalf("leader %d/%d became %d/%d", id, term, id2, term2)
	}
}

// Bug: messages already in flight when a partition began were still
// delivered across it, so a "partitioned" leader kept its followers.
func TestRegression_InFlightMessagesDoNotCrossANewPartition(t *testing.T) {
	c := cluster(t, election.DefaultRaftConfig(), 0, 1)
	c.RunUntil(500, hasLeader(c))
	c.Tick()
	before := c.NetStats()
	inFlight := before.Sent - before.Delivered - before.Dropped - before.Blocked
	if inFlight == 0 {
		t.Fatal("the test needs messages in flight")
	}
	leader, _, _ := c.Leader()
	c.Partition([]int{leader})
	c.Run(3) // the longest delay; no follower times out this soon
	// Every message so far goes to or from the leader, so none may arrive.
	if after := c.NetStats(); after.Delivered != before.Delivered || after.Blocked < before.Blocked+inFlight {
		t.Fatalf("%d messages were in flight at the split: before %+v, after %+v", inFlight, before, after)
	}
}

// Bug: the bully election let the starter win if any higher node was slow
// to answer, instead of the highest live node.
func TestRegression_BullyAlwaysElectsHighestLiveNode(t *testing.T) {
	b := election.NewBully(1, 2, 3, 4, 5, 6, 7)
	b.Fail(7)
	b.Fail(5)
	if r := b.Elect(1); r.Leader != 6 {
		t.Fatalf("leader %d", r.Leader)
	}
}

var t0 = time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)

// Bug: Acquire by the node that already held the lock issued a new token,
// so a client that retried a timed-out Acquire fenced off its own writes.
func TestRegression_RetriedAcquireKeepsTheFencingToken(t *testing.T) {
	clk := election.NewFakeClock(t0)
	svc := election.NewLockService(clk)
	store := election.NewFencedStorage()
	first, _ := svc.Acquire("A", 10*time.Second)
	_ = store.Write("A", first.Token, "k", "v1")
	retry, _ := svc.Acquire("A", 10*time.Second)
	if retry.Token != first.Token {
		t.Fatalf("token %d -> %d", first.Token, retry.Token)
	}
	if err := store.Write("A", first.Token, "k", "v2"); err != nil {
		t.Fatal(err)
	}
}

// Bug: FencedStorage required a strictly greater token, so a leader could
// write once per lease and every later write was fenced.
func TestRegression_FencingAcceptsRepeatedWritesWithTheSameToken(t *testing.T) {
	s := election.NewFencedStorage()
	for i := 0; i < 3; i++ {
		if err := s.Write("A", 7, "k", "v"); err != nil {
			t.Fatalf("write %d: %v", i, err)
		}
	}
}

// Bug: Release reset the token counter, so the next holder got token 1
// again and the storage could not tell the old leader from the new one.
func TestRegression_ReleaseDoesNotRewindTokens(t *testing.T) {
	clk := election.NewFakeClock(t0)
	svc := election.NewLockService(clk)
	a, _ := svc.Acquire("A", time.Second)
	_ = svc.Release(a)
	b, _ := svc.Acquire("B", time.Second)
	if b.Token <= a.Token {
		t.Fatalf("B got token %d after A's %d", b.Token, a.Token)
	}
	s := election.NewFencedStorage()
	_ = s.Write("B", b.Token, "k", "b")
	if err := s.Write("A", a.Token, "k", "a"); !errors.Is(err, election.ErrFenced) {
		t.Fatal("old holder's write accepted")
	}
}

// ---- Regressions of the replication half (raftlog.go, reads.go, snapshot.go,
// membership.go). ----

func replCluster(t *testing.T, ids []int, cfg election.RaftConfig, seed uint64) *election.Cluster {
	t.Helper()
	c, err := election.NewCluster(ids, cfg, election.NetConfig{MinDelay: 1, MaxDelay: 3}, seed)
	if err != nil {
		t.Fatal(err)
	}
	return c
}

func ready(c *election.Cluster) func() bool {
	return func() bool { id, _, ok := c.Leader(); return ok && c.Ready(id) }
}

func mustPut(t *testing.T, c *election.Cluster, cmd election.Command) *election.Proposal {
	t.Helper()
	if !c.RunUntil(2000, ready(c)) {
		t.Fatal("no ready leader")
	}
	id, _, _ := c.Leader()
	p, err := c.Propose(id, cmd)
	if err != nil {
		t.Fatal(err)
	}
	if done, err := c.Await(p, 300); !done || err != nil {
		t.Fatalf("%+v: %v %v", cmd, done, err)
	}
	return p
}

// Bug: a proposal was reported committed as soon as *some* entry at its
// index was applied. After a deposed leader's log was repaired, the index
// held another leader's entry, and the client was told its write
// succeeded although it was thrown away.
func TestRegression_OverwrittenProposalWasReportedCommitted(t *testing.T) {
	cfg := election.ReplicationConfig()
	cfg.CheckQuorum = false
	c := replCluster(t, scenarios.FiveNodes, cfg, 1)
	mustPut(t, c, election.Command{Kind: "put", Key: "x", Value: "1"})
	old, _, _ := c.Leader()
	c.Partition([]int{old})
	stale, _ := c.Propose(old, election.Command{Kind: "put", Key: "x", Value: "lost"})
	c.Run(300)
	nl, _, _ := c.Leader()
	p, _ := c.Propose(nl, election.Command{Kind: "put", Key: "x", Value: "2"})
	c.Await(p, 100)
	c.Heal()
	c.Run(200)
	if done, err := stale.Result(); !done || !errors.Is(err, election.ErrLost) {
		t.Fatalf("stale proposal: done=%v err=%v", done, err)
	}
	if v := c.StateMachine(old)["x"]; v != "2" {
		t.Fatalf("x=%q on the old leader", v)
	}
}

// Bug: a follower set its commit index to the leader's without the
// min(leaderCommit, last new entry) rule. A heartbeat that matched at an
// early index then committed a stale tail of a deposed leader's entries.
// Seen with a lagging old leader rejoining while the new leader's commit
// index was ahead. The bug needs a message that matches without reaching the
// conflict (which would cut the tail), so the two leaders share a prefix and
// each message carries one entry.
func TestRegression_FollowerCommittedAStaleTail(t *testing.T) {
	for seed := uint64(1); seed <= 10; seed++ {
		cfg := election.ReplicationConfig()
		cfg.CheckQuorum = false
		cfg.MaxEntriesPerMessage = 1
		c := replCluster(t, scenarios.FiveNodes, cfg, seed)
		mustPut(t, c, election.Command{Kind: "put", Key: "x", Value: "1"})
		old, _, _ := c.Leader()
		c.Partition([]int{old})
		for i := 0; i < 5; i++ {
			_, _ = c.Propose(old, election.Command{Kind: "put", Key: "x", Value: fmt.Sprint("stale-", i)})
		}
		c.Run(300)
		for i := 0; i < 10; i++ {
			mustPut(t, c, election.Command{Kind: "put", Key: "y", Value: fmt.Sprint(i)})
		}
		c.Heal()
		c.Run(300)
		for _, e := range c.Events() {
			if e.Kind == "safety-violation" {
				t.Fatalf("seed %d: %+v", seed, e)
			}
		}
		if v := c.StateMachine(old)["x"]; v != "1" {
			t.Fatalf("seed %d: old leader applied x=%q", seed, v)
		}
	}
}

// Bug: snapshots kept the key-value data but not the client sessions, so
// after compaction (or a restart from a snapshot) a client's retry of an
// old write was applied a second time and overwrote a newer value.
func TestRegression_SnapshotKeepsClientSessions(t *testing.T) {
	cfg := election.ReplicationConfig()
	cfg.SnapshotEvery = 5
	c := replCluster(t, scenarios.FiveNodes, cfg, 2)
	retry := election.Command{Kind: "put", Key: "x", Value: "old", Client: "alice", Seq: 1}
	mustPut(t, c, retry)
	mustPut(t, c, election.Command{Kind: "put", Key: "x", Value: "new", Client: "bob", Seq: 1})
	for i := 0; i < 10; i++ {
		mustPut(t, c, election.Command{Kind: "put", Key: fmt.Sprint("pad", i), Value: "v"})
	}
	for _, id := range scenarios.FiveNodes {
		c.Crash(id)
		c.Restart(id)
	}
	p := mustPut(t, c, retry) // alice's client retries its first write late
	if !p.Duplicate() {
		t.Fatal("retry was applied again")
	}
	l, _, _ := c.Leader()
	if v := c.StateMachine(l)["x"]; v != "new" {
		t.Fatalf("x=%q", v)
	}
}

// Bug: a restarted node forgot when it last heard from a leader and
// granted pre-votes at once. A follower could then be elected right after
// the leader failed, while the old leader's lease was still valid, and
// lease reads became unsafe. A restarted node now waits a full election
// timeout before it grants a pre-vote.
func TestRegression_RestartedNodeGrantsNoPreVoteForAnElectionTimeout(t *testing.T) {
	for seed := uint64(1); seed <= 20; seed++ {
		cfg := election.ReplicationConfig()
		c := replCluster(t, []int{1, 2, 3}, cfg, seed)
		mustPut(t, c, election.Command{Kind: "put", Key: "x", Value: "1"})
		l, _, _ := c.Leader()
		f1, f2 := l%3+1, (l+1)%3+1
		c.Crash(f1)
		c.Run(50)
		// Cut the leader off and restart f1 just before f2 times out: f2
		// needs f1's pre-vote, and f1 has only just come back.
		c.Partition([]int{l})
		c.RunUntil(100, func() bool { return c.Now() >= c.ElectionDeadline(f2)-3 })
		c.Restart(f1)
		restart := c.Now()
		c.RunUntil(300, func() bool { id, _, ok := c.Leader(); return ok && id != l })
		for _, e := range c.Events() {
			if e.Kind == "leader" && e.Tick > restart && e.Tick-restart < cfg.ElectionTimeoutMin {
				t.Fatalf("seed %d: node %d elected %d ticks after a restart", seed, e.Node, e.Tick-restart)
			}
		}
	}
}

// Bug: AddServer did not check for a pending change, so two changes went
// into the log back to back and old and new majorities could be disjoint.
func TestRegression_SecondMembershipChangeIsRefusedUntilTheFirstCommits(t *testing.T) {
	c := replCluster(t, []int{1, 2, 3}, election.ReplicationConfig(), 1)
	mustPut(t, c, election.Command{Kind: "put", Key: "a", Value: "1"})
	if _, err := c.AddServer(4); err != nil {
		t.Fatal(err)
	}
	if _, err := c.AddServer(5); !errors.Is(err, election.ErrConfigChangeInProgress) {
		t.Fatalf("second change: %v", err)
	}
	if _, err := c.RemoveServer(1); !errors.Is(err, election.ErrConfigChangeInProgress) {
		t.Fatalf("removal during a change: %v", err)
	}
}

// Bug: a leader cut off from the majority served "linearizable" reads
// from its own state without confirming it still led, returning values
// the new leader had already overwritten.
func TestRegression_ReadIndexOnACutOffLeaderNeverAnswers(t *testing.T) {
	cfg := election.ReplicationConfig()
	cfg.CheckQuorum = false
	c := replCluster(t, scenarios.FiveNodes, cfg, 1)
	mustPut(t, c, election.Command{Kind: "put", Key: "x", Value: "1"})
	old, _, _ := c.Leader()
	c.Partition([]int{old})
	c.Run(200)
	nl, _, _ := c.Leader()
	p, _ := c.Propose(nl, election.Command{Kind: "put", Key: "x", Value: "2"})
	c.Await(p, 100)
	if r := c.ReadNow(old, "x", election.ReadLinearizable, 200); r.Err == "" {
		t.Fatalf("cut-off leader answered %+v", r)
	}
}

// Bug: the leader sent a full snapshot with every heartbeat to a follower
// that needed one, including a crashed follower: hundreds of copies of
// the whole state. It now sends one per election timeout until acked.
func TestRegression_SnapshotIsNotResentWithEveryHeartbeat(t *testing.T) {
	cfg := election.ReplicationConfig()
	cfg.SnapshotEvery = 10
	c := replCluster(t, scenarios.FiveNodes, cfg, 3)
	c.RunUntil(2000, ready(c))
	l, _, _ := c.Leader()
	c.Crash(l%5 + 1)
	for i := 0; i < 30; i++ {
		mustPut(t, c, election.Command{Kind: "put", Key: fmt.Sprint("k", i), Value: "v"})
	}
	before, start := c.Counters(l).SnapshotsSent, c.Now()
	c.Run(300) // 60 heartbeats
	sent := c.Counters(l).SnapshotsSent - before
	if max := (c.Now()-start)/cfg.ElectionTimeoutMin + 1; sent > max {
		t.Fatalf("%d snapshots in %d ticks to a dead follower (at most %d)", sent, c.Now()-start, max)
	}
}
