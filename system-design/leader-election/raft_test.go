// Unit tests for raft.go in the leader-election package.
//
// Author: Animesh Kumar Dubey

package election

import (
	"reflect"
	"testing"
)

func TestNewClusterRejectsBadConfig(t *testing.T) {
	net := NetConfig{MinDelay: 1, MaxDelay: 3}
	bad := []struct {
		name string
		ids  []int
		cfg  RaftConfig
	}{
		{"no nodes", nil, DefaultRaftConfig()},
		{"zero id", []int{0, 1}, DefaultRaftConfig()},
		{"duplicate id", []int{1, 2, 2}, DefaultRaftConfig()},
		{"min equals max", five, RaftConfig{ElectionTimeoutMin: 10, ElectionTimeoutMax: 10, HeartbeatInterval: 2}},
		{"heartbeat not below timeout", five, RaftConfig{ElectionTimeoutMin: 10, ElectionTimeoutMax: 20, HeartbeatInterval: 10}},
		{"zero heartbeat", five, RaftConfig{ElectionTimeoutMin: 10, ElectionTimeoutMax: 20}},
	}
	for _, b := range bad {
		if _, err := NewCluster(b.ids, b.cfg, net, 1); err == nil {
			t.Errorf("%s: accepted", b.name)
		}
	}
}

func TestRaftElectsOneLeaderEveryoneFollows(t *testing.T) {
	c := newTestCluster(t, 1, 0)
	id, term := elect(t, c)
	c.Run(10) // let the first heartbeats arrive
	for _, s := range c.Statuses() {
		if s.Term != term || s.Leader != id {
			t.Fatalf("node %d: term %d leader %d, want %d/%d", s.ID, s.Term, s.Leader, term, id)
		}
		if (s.ID == id) != (s.Role == "leader") {
			t.Fatalf("node %d has role %s", s.ID, s.Role)
		}
	}
	if len(c.Leaders()) != 1 {
		t.Fatalf("leaders %v", c.Leaders())
	}
	assertElectionSafety(t, c)
}

func TestRaftLeaderStaysWhileHealthy(t *testing.T) {
	c := newTestCluster(t, 3, 0)
	id, term := elect(t, c)
	c.Run(500)
	if id2, term2, _ := c.Leader(); id2 != id || term2 != term {
		t.Fatalf("leader changed on a healthy network: %d/%d -> %d/%d", id, term, id2, term2)
	}
}

func TestRaftSingleNodeLeadsItself(t *testing.T) {
	c, err := NewCluster([]int{7}, DefaultRaftConfig(), NetConfig{}, 1)
	if err != nil {
		t.Fatal(err)
	}
	if id, term := elect(t, c); id != 7 || term != 1 {
		t.Fatalf("%d/%d", id, term)
	}
}

func TestRaftEachNodeVotesOncePerTerm(t *testing.T) {
	for seed := uint64(1); seed <= 20; seed++ {
		c := newTestCluster(t, seed, 200)
		c.Run(600)
		type nt struct{ node, term int }
		seen := map[nt]bool{}
		for _, e := range c.Events() {
			if e.Kind != "vote" {
				continue
			}
			k := nt{e.Node, e.Term}
			if seen[k] {
				t.Fatalf("seed %d: node %d voted twice in term %d", seed, e.Node, e.Term)
			}
			seen[k] = true
		}
		assertElectionSafety(t, c)
	}
}

func TestRaftReelectsAfterLeaderCrash(t *testing.T) {
	c := newTestCluster(t, 1, 0)
	old, oldTerm := elect(t, c)
	c.Crash(old)
	id, term := elect(t, c)
	if id == old || term <= oldTerm {
		t.Fatalf("new leader %d/%d after %d/%d crashed", id, term, old, oldTerm)
	}
	if s := c.Status(old); s.Up {
		t.Fatal("crashed node reported up")
	}
}

func TestRaftRestartKeepsTermAndVote(t *testing.T) {
	c := newTestCluster(t, 1, 0)
	leader, _ := elect(t, c)
	follower := leader%5 + 1
	before := c.Status(follower)
	c.Crash(follower)
	c.Restart(follower)
	after := c.Status(follower)
	if after.Term != before.Term || after.VotedFor != before.VotedFor || after.Role != "follower" || after.Leader != 0 {
		t.Fatalf("before %+v after %+v", before, after)
	}
	c.Restart(follower) // restarting a running node is a no-op
	c.Crash(99)         // unknown nodes are ignored
	c.Run(20)
	if s := c.Status(follower); s.Leader != leader {
		t.Fatalf("restarted node did not rejoin: %+v", s)
	}
	if (c.Status(99) != NodeStatus{}) {
		t.Fatal("unknown node must have a zero status")
	}
}

func TestRaftMinorityCannotElect(t *testing.T) {
	c := newTestCluster(t, 2, 0)
	leader, _ := elect(t, c)
	var minority []int
	for _, id := range five {
		if id != leader && len(minority) < 2 {
			minority = append(minority, id)
		}
	}
	c.Partition(minority)
	c.Run(300)
	for _, id := range minority {
		if s := c.Status(id); s.Role == "leader" {
			t.Fatalf("node %d leads with only 2 of 5 votes: %+v", id, s)
		}
	}
	if l, _, _ := c.Leader(); l != leader {
		t.Fatalf("majority side lost its leader: %d", l)
	}
}

func TestRaftCheckQuorumDeposesCutOffLeader(t *testing.T) {
	c := newTestCluster(t, 1, 0)
	old, oldTerm := elect(t, c)
	c.Partition([]int{old})
	c.Run(100)
	if s := c.Status(old); s.Role == "leader" {
		t.Fatalf("isolated leader still leads: %+v", s)
	}
	id, term, ok := c.Leader()
	if !ok || id == old || term <= oldTerm {
		t.Fatalf("majority did not elect: %d/%d", id, term)
	}
}

func TestRaftWithoutCheckQuorumStaleLeaderStepsDownOnHeal(t *testing.T) {
	cfg := DefaultRaftConfig()
	cfg.CheckQuorum = false
	c, _ := NewCluster(five, cfg, NetConfig{MinDelay: 1, MaxDelay: 3}, 1)
	old, oldTerm := elect(t, c)
	c.Partition([]int{old})
	c.Run(100)
	ls := c.Leaders()
	if ls[old] != oldTerm || len(ls) != 2 {
		t.Fatalf("expected a stale leader beside a new one, got %v", ls)
	}
	// Leader() prefers the highest term, as a client should.
	if id, term, _ := c.Leader(); id == old || term <= oldTerm {
		t.Fatalf("Leader() returned the stale one: %d/%d", id, term)
	}
	c.Heal()
	c.Run(50)
	if s := c.Status(old); s.Role == "leader" {
		t.Fatalf("stale leader kept leading after heal: %+v", s)
	}
	assertElectionSafety(t, c)
}

func TestRaftSameSeedSameHistory(t *testing.T) {
	run := func() []Event {
		c := newTestCluster(t, 9, 150)
		c.Run(300)
		c.Partition([]int{1, 2})
		c.Run(200)
		c.Heal()
		c.Run(200)
		return c.Events()
	}
	if a, b := run(), run(); !reflect.DeepEqual(a, b) {
		t.Fatal("same seed produced different histories")
	}
}

func TestRaftFixedTimeoutsSplitVoteForever(t *testing.T) {
	cfg := DefaultRaftConfig()
	cfg.ElectionTimeoutMax = cfg.ElectionTimeoutMin + 1 // every draw is the same
	c, _ := NewCluster(five, cfg, NetConfig{MinDelay: 1, MaxDelay: 3}, 1)
	c.Run(1000)
	if _, _, ok := c.Leader(); ok {
		t.Fatal("expected a livelock of split votes")
	}
	if s := c.Status(1); s.Term < 50 {
		t.Fatalf("term only %d after 1000 ticks", s.Term)
	}
}

func TestRaftElectionSafetyUnderHeavyLossAndChurn(t *testing.T) {
	for seed := uint64(1); seed <= 15; seed++ {
		c := newTestCluster(t, seed, 400)
		for round := 0; round < 4; round++ {
			c.Run(150)
			c.Partition([]int{int(seed%5) + 1, round + 1})
			c.Run(100)
			c.Heal()
		}
		assertElectionSafety(t, c)
	}
}

func TestRaftTwoNodeClusterNeedsBoth(t *testing.T) {
	c, _ := NewCluster([]int{1, 2}, DefaultRaftConfig(), NetConfig{MinDelay: 1, MaxDelay: 2}, 4)
	leader, _ := elect(t, c)
	c.Crash(leader%2 + 1)
	c.Run(200)
	if _, _, ok := c.Leader(); ok {
		t.Fatal("one of two nodes is not a majority")
	}
}

func TestRoleString(t *testing.T) {
	if Follower.String() != "follower" || Candidate.String() != "candidate" || Leader.String() != "leader" {
		t.Fatal("role names")
	}
}

func TestNetStatsCountMessages(t *testing.T) {
	c := newTestCluster(t, 1, 0)
	elect(t, c)
	s := c.NetStats()
	if s.Sent == 0 || s.Dropped != 0 || s.Blocked != 0 || s.Delivered > s.Sent {
		t.Fatalf("%+v", s)
	}
	if c.IDs()[4] != 5 || c.Now() == 0 {
		t.Fatal("ids/now")
	}
}

// The counter behind raft_leader_changes_seen_total: losing the leader and
// finding the same one again is no change.
func TestLeaderChangesCountsOnlyDifferentLeaders(t *testing.T) {
	c := newReplCluster(t, five, true, 0, 1)
	put(t, c, "a", "1")
	converge(t, c)
	leader, term := elect(t, c)
	f := leader%5 + 1
	for i := 0; i < 5; i++ {
		c.Partition([]int{f})
		c.Run(60)
		c.Heal()
		c.Run(60)
	}
	if id, now, _ := c.Leader(); id != leader || now != term {
		t.Fatalf("setup: leader %d/%d became %d/%d", leader, term, id, now)
	}
	if n := c.Counters(f).LeaderChanges; n != 1 {
		t.Fatalf("node %d followed only leader %d, but counted %d changes", f, leader, n)
	}
	c.Crash(leader)
	id, _ := elect(t, c)
	c.Run(20)
	for _, n := range five {
		if n != leader && n != id && c.Counters(n).LeaderChanges != 2 {
			t.Errorf("node %d: %d changes after a new leader", n, c.Counters(n).LeaderChanges)
		}
	}
}

func TestEventHistoryIsBoundedAndCanBeFollowed(t *testing.T) {
	c := newTestCluster(t, 1, 0)
	seen, total := 0, 0
	for i := 0; i < 2*maxEvents+10; i++ {
		c.mu.Lock()
		c.record(1, "test", i, "")
		c.mu.Unlock()
		if i%1000 == 0 {
			var evs []Event
			evs, seen = c.EventsSince(seen)
			for _, e := range evs {
				if e.Term != total {
					t.Fatalf("event %d follows event %d", e.Term, total-1)
				}
				total++
			}
		}
	}
	if evs, _ := c.EventsSince(seen); len(evs)+total != 2*maxEvents+10 {
		t.Fatalf("followed %d events, then %d", total, len(evs))
	}
	evs := c.Events()
	if len(evs) > maxEvents || evs[len(evs)-1].Term != 2*maxEvents+9 {
		t.Fatalf("%d events kept, the last is %d", len(evs), evs[len(evs)-1].Term)
	}
	if evs, _ := c.EventsSince(1 << 40); len(evs) != 0 {
		t.Fatalf("%d events after the end", len(evs))
	}
}
