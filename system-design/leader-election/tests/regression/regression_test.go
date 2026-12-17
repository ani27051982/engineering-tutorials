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
	cfg := election.DefaultRaftConfig()
	cfg.CheckQuorum = false
	c := cluster(t, cfg, 0, 1)
	c.RunUntil(500, hasLeader(c))
	old, _, _ := c.Leader()
	c.Partition([]int{old})
	c.Run(100)
	newLeader, newTerm, _ := c.Leader()
	c.Heal()
	c.Run(50)
	for _, s := range c.Statuses() {
		if s.Term != newTerm || s.Leader != newLeader {
			t.Fatalf("node %d follows %d in term %d, want %d in %d", s.ID, s.Leader, s.Term, newLeader, newTerm)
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
	c.Run(4) // heartbeats are in flight now
	before := c.NetStats().Blocked
	leader, _, _ := c.Leader()
	c.Partition([]int{leader})
	c.Run(3)
	if c.NetStats().Blocked == before {
		t.Fatal("no in-flight message was stopped by the new partition")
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
