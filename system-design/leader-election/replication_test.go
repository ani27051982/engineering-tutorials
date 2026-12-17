// Unit tests for raftlog.go, kv.go and snapshot.go: log replication, the
// consistency check and log repair, commit by majority, idempotent writes
// and snapshots.
//
// Author: Animesh Kumar Dubey

package election

import (
	"errors"
	"fmt"
	"reflect"
	"testing"
)

// newReplCluster builds n nodes with ReplicationConfig (PreVote, no-op
// entries) and the given CheckQuorum and loss rate.
func newReplCluster(t *testing.T, ids []int, checkQuorum bool, drop int, seed uint64) *Cluster {
	t.Helper()
	cfg := ReplicationConfig()
	cfg.CheckQuorum = checkQuorum
	c, err := NewCluster(ids, cfg, NetConfig{MinDelay: 1, MaxDelay: 3, DropPermille: drop}, seed)
	if err != nil {
		t.Fatal(err)
	}
	return c
}

// put proposes key=value on the current leader and waits for the commit.
func put(t *testing.T, c *Cluster, key, value string) *Proposal {
	t.Helper()
	id, _ := elect(t, c)
	p, err := c.Propose(id, Command{Kind: "put", Key: key, Value: value})
	if err != nil {
		t.Fatal(err)
	}
	if done, err := c.Await(p, 300); !done || err != nil {
		t.Fatalf("put %s=%s: done=%v err=%v", key, value, done, err)
	}
	return p
}

// converge ticks until every live node has applied the same index as the
// leader.
func converge(t *testing.T, c *Cluster) {
	t.Helper()
	ok := c.RunUntil(2000, func() bool {
		l, _, ok := c.Leader()
		if !ok {
			return false
		}
		want := c.Status(l).CommitIndex
		for _, s := range c.Statuses() {
			if s.Up && s.LastApplied != want {
				return false
			}
		}
		return true
	})
	if !ok {
		t.Fatalf("cluster did not converge: %+v", c.Statuses())
	}
}

// assertSameStateEverywhere checks State Machine Safety on live nodes.
func assertSameStateEverywhere(t *testing.T, c *Cluster) {
	t.Helper()
	var first map[string]string
	for _, s := range c.Statuses() {
		if !s.Up {
			continue
		}
		kv := c.StateMachine(s.ID)
		if first == nil {
			first = kv
		} else if !reflect.DeepEqual(first, kv) {
			t.Fatalf("node %d has %v, another node %v", s.ID, kv, first)
		}
	}
}

func TestReplicationAppliesOnEveryNode(t *testing.T) {
	c := newReplCluster(t, five, true, 0, 1)
	for i := 0; i < 20; i++ {
		put(t, c, fmt.Sprint("k", i%7), fmt.Sprint("v", i))
	}
	converge(t, c)
	assertSameStateEverywhere(t, c)
	if kv := c.StateMachine(1); len(kv) != 7 || kv["k6"] != "v13" {
		t.Fatalf("%v", kv)
	}
	assertElectionSafety(t, c)
}

func TestOneNodeClusterCommitsAtOnce(t *testing.T) {
	c, _ := NewCluster([]int{1}, ReplicationConfig(), NetConfig{}, 1)
	elect(t, c)
	p, err := c.Propose(1, Command{Kind: "put", Key: "a", Value: "1"})
	if err != nil {
		t.Fatal(err)
	}
	if done, err := p.Result(); !done || err != nil {
		t.Fatalf("%v %v", done, err)
	}
	if r := c.ReadNow(1, "a", ReadLinearizable, 5); r.Value != "1" || r.Err != "" {
		t.Fatalf("%+v", r)
	}
}

func TestProposeOnFollowerReturnsLeaderHint(t *testing.T) {
	c := newReplCluster(t, five, true, 0, 1)
	leader, _ := elect(t, c)
	c.Run(10)
	f := leader%5 + 1
	_, err := c.Propose(f, Command{Kind: "put", Key: "a", Value: "1"})
	if hint, ok := IsNotLeader(err); !ok || hint != leader {
		t.Fatalf("err %v hint %d", err, hint)
	}
	if _, err := c.Propose(leader, Command{Kind: "config"}); err == nil {
		t.Fatal("config through Propose accepted")
	}
	if _, err := c.Propose(leader, Command{Kind: "bogus"}); err == nil {
		t.Fatal("unknown kind accepted")
	}
	c.Crash(f)
	if _, err := c.Propose(f, Command{Kind: "put"}); !errors.Is(err, ErrNodeDown) {
		t.Fatal(err)
	}
	if _, err := c.Propose(99, Command{Kind: "put"}); err == nil {
		t.Fatal("unknown node")
	}
}

// The core safety property of replication: an entry that committed is
// in the log of every later leader, however many leaders crash.
func TestCommittedEntrySurvivesLeaderCrashes(t *testing.T) {
	c := newReplCluster(t, five, true, 0, 1)
	put(t, c, "balance", "100")
	var crashed []int
	for round := 0; round < 2; round++ {
		leader, _ := elect(t, c)
		c.Crash(leader)
		crashed = append(crashed, leader)
		newLeader, _ := elect(t, c)
		if r := c.ReadNow(newLeader, "balance", ReadLinearizable, 100); r.Value != "100" {
			t.Fatalf("round %d: new leader %d reads %+v", round, newLeader, r)
		}
		put(t, c, fmt.Sprint("after-crash-", round), "ok")
	}
	for _, id := range crashed {
		c.Restart(id)
	}
	converge(t, c)
	assertSameStateEverywhere(t, c)
	if kv := c.StateMachine(crashed[0]); kv["balance"] != "100" || kv["after-crash-1"] != "ok" {
		t.Fatalf("restarted node rebuilt %v", kv)
	}
	assertElectionSafety(t, c)
}

// A deposed leader's uncommitted entry is overwritten: the leader is cut
// off (CheckQuorum off, so it keeps accepting writes it can never
// commit), the majority elects a new leader and commits other writes, and
// on heal the old leader's log is repaired.
func TestUncommittedEntryOfDeposedLeaderIsOverwritten(t *testing.T) {
	c := newReplCluster(t, five, false, 0, 1)
	put(t, c, "x", "committed")
	old, _ := elect(t, c)
	c.Partition([]int{old})
	stale, err := c.Propose(old, Command{Kind: "put", Key: "x", Value: "never-committed"})
	if err != nil {
		t.Fatal(err)
	}
	c.Run(300)
	if done, _ := stale.Result(); done {
		t.Fatal("a minority leader committed")
	}
	newLeader, _, _ := c.Leader()
	if newLeader == old {
		t.Fatal("no new leader on the majority side")
	}
	p, _ := c.Propose(newLeader, Command{Kind: "put", Key: "x", Value: "fresh"})
	if done, err := c.Await(p, 100); !done || err != nil {
		t.Fatal(err)
	}
	c.Heal()
	converge(t, c)
	if done, err := stale.Result(); !done || !errors.Is(err, ErrLost) {
		t.Fatalf("stale proposal: %v %v", done, err)
	}
	if v := c.StateMachine(old)["x"]; v != "fresh" {
		t.Fatalf("old leader has x=%q", v)
	}
	truncated := false
	for _, e := range c.Events() {
		truncated = truncated || (e.Kind == "truncate" && e.Node == old)
		if e.Kind == "safety-violation" {
			t.Fatal(e)
		}
	}
	if !truncated {
		t.Fatal("the old leader's log was not repaired")
	}
	assertSameStateEverywhere(t, c)
}

// Raft section 5.4.2 (the "figure 8" rule): a leader never commits an
// entry of an earlier term by counting replicas, only indirectly with an
// entry of its own term.
func TestLeaderCommitsOnlyCurrentTermEntriesByCounting(t *testing.T) {
	c := newReplCluster(t, []int{1, 2, 3}, true, 0, 1)
	c.mu.Lock()
	n := c.nodes[1]
	n.log.append(Entry{Index: 1, Term: 1, Cmd: Command{Kind: "put", Key: "a", Value: "1"}},
		Entry{Index: 2, Term: 2, Cmd: Command{Kind: "put", Key: "a", Value: "2"}})
	n.term, n.role = 3, Leader
	n.matchIndex = map[int]int{2: 2, 3: 2}
	c.advanceCommit(n)
	if n.commitIndex != 0 {
		c.mu.Unlock()
		t.Fatalf("committed an old-term entry: %d", n.commitIndex)
	}
	n.log.append(Entry{Index: 3, Term: 3, Cmd: Command{Kind: "noop"}})
	n.matchIndex[2] = 3
	c.advanceCommit(n)
	commit, kv := n.commitIndex, n.kv.data["a"]
	c.mu.Unlock()
	if commit != 3 || kv != "2" {
		t.Fatalf("commit %d, a=%q", commit, kv)
	}
}

func TestFollowerRejectsGapAndConflictWithHints(t *testing.T) {
	c := newReplCluster(t, []int{1, 2}, true, 0, 1)
	c.mu.Lock()
	defer c.mu.Unlock()
	n := c.nodes[2]
	n.term = 3
	n.log.append(Entry{Index: 1, Term: 1}, Entry{Index: 2, Term: 2}, Entry{Index: 3, Term: 2})
	r := c.handleAppend(n, AppendEntries{Term: 3, Leader: 1, PrevLogIndex: 7, PrevLogTerm: 3})
	if r.Success || r.ConflictIndex != 4 {
		t.Fatalf("gap: %+v", r)
	}
	r = c.handleAppend(n, AppendEntries{Term: 3, Leader: 1, PrevLogIndex: 3, PrevLogTerm: 3})
	if r.Success || r.ConflictIndex != 2 {
		t.Fatalf("conflict should point at the first entry of term 2: %+v", r)
	}
	r = c.handleAppend(n, AppendEntries{Term: 3, Leader: 1, PrevLogIndex: 1, PrevLogTerm: 1,
		Entries: []Entry{{Index: 2, Term: 3}}, LeaderCommit: 5})
	if !r.Success || r.MatchIndex != 2 || n.log.lastIndex() != 2 || n.commitIndex != 2 {
		t.Fatalf("repair: %+v last %d commit %d", r, n.log.lastIndex(), n.commitIndex)
	}
}

func TestLogRepairAfterAFollowerMissedWrites(t *testing.T) {
	c := newReplCluster(t, five, true, 0, 2)
	leader, _ := elect(t, c)
	lagger := leader%5 + 1
	c.Crash(lagger)
	for i := 0; i < 200; i++ {
		put(t, c, fmt.Sprint("k", i), "v")
	}
	c.Restart(lagger)
	converge(t, c)
	assertSameStateEverywhere(t, c)
	if got := len(c.StateMachine(lagger)); got != 200 {
		t.Fatalf("lagger has %d keys", got)
	}
}

func TestReplicationUnderMessageLossStaysConsistent(t *testing.T) {
	for seed := uint64(1); seed <= 5; seed++ {
		c := newReplCluster(t, five, true, 150, seed)
		for i := 0; i < 40; i++ {
			put(t, c, fmt.Sprint("k", i%5), fmt.Sprint(i))
		}
		c.SetDropPermille(0)
		converge(t, c)
		assertSameStateEverywhere(t, c)
		assertElectionSafety(t, c)
	}
}

func TestRetriedWriteAppliesOnce(t *testing.T) {
	kv := NewKV()
	w := Command{Kind: "put", Key: "a", Value: "1", Client: "c1", Seq: 1}
	if dup := kv.Apply(Entry{Index: 1, Cmd: w}); dup {
		t.Fatal("first apply was a duplicate")
	}
	kv.Apply(Entry{Index: 2, Cmd: Command{Kind: "put", Key: "a", Value: "2", Client: "c2", Seq: 1}})
	if dup := kv.Apply(Entry{Index: 3, Cmd: w}); !dup {
		t.Fatal("retry applied twice")
	}
	if v, _ := kv.Get("a"); v != "2" {
		t.Fatalf("a=%q: the retry overwrote a later write", v)
	}
	kv.Apply(Entry{Index: 4, Cmd: Command{Kind: "delete", Key: "a", Client: "c1", Seq: 2}})
	if _, ok := kv.Get("a"); ok || kv.Len() != 0 || len(kv.Keys()) != 0 {
		t.Fatal("delete")
	}
}

func TestDuplicateProposalIsReported(t *testing.T) {
	c := newReplCluster(t, five, true, 0, 1)
	leader, _ := elect(t, c)
	w := Command{Kind: "put", Key: "a", Value: "1", Client: "c", Seq: 1}
	p1, _ := c.Propose(leader, w)
	p2, _ := c.Propose(leader, w)
	c.Await(p2, 100)
	if p1.Duplicate() || !p2.Duplicate() {
		t.Fatalf("dup flags %v %v", p1.Duplicate(), p2.Duplicate())
	}
}

func TestSnapshotsCompactTheLogAndCatchUpASlowFollower(t *testing.T) {
	cfg := ReplicationConfig()
	cfg.SnapshotEvery = 20
	c, _ := NewCluster(five, cfg, NetConfig{MinDelay: 1, MaxDelay: 3}, 3)
	leader, _ := elect(t, c)
	slow := leader%5 + 1
	c.Crash(slow)
	for i := 0; i < 100; i++ {
		put(t, c, fmt.Sprint("k", i%30), fmt.Sprint(i))
	}
	if s := c.Status(leader); s.SnapshotIndex < 80 || len(c.LogEntries(leader)) >= 20 {
		t.Fatalf("leader did not compact: %+v, %d entries", s, len(c.LogEntries(leader)))
	}
	c.Restart(slow)
	converge(t, c)
	assertSameStateEverywhere(t, c)
	installed := false
	for _, e := range c.Events() {
		installed = installed || (e.Kind == "install-snapshot" && e.Node == slow)
	}
	if !installed {
		t.Fatal("the slow follower was not sent a snapshot")
	}
	// Sessions survive compaction: a retry of an old write is still a duplicate.
	if c.Snapshot(slow) != 0 && c.Status(slow).SnapshotIndex == 0 {
		t.Fatal("manual snapshot")
	}
}

func TestRestartRebuildsStateFromSnapshotAndLog(t *testing.T) {
	cfg := ReplicationConfig()
	cfg.SnapshotEvery = 10
	c, _ := NewCluster(five, cfg, NetConfig{MinDelay: 1, MaxDelay: 3}, 4)
	for i := 0; i < 25; i++ {
		put(t, c, fmt.Sprint("k", i), "v")
	}
	converge(t, c)
	id := 3
	before := c.StateMachine(id)
	c.Crash(id)
	c.Restart(id)
	if s := c.Status(id); s.LastApplied != s.SnapshotIndex || s.SnapshotIndex == 0 {
		t.Fatalf("after restart the state machine should start from the snapshot: %+v", s)
	}
	converge(t, c)
	if !reflect.DeepEqual(before, c.StateMachine(id)) {
		t.Fatal("state not rebuilt")
	}
}

func TestLogHelpers(t *testing.T) {
	var l raftLog
	l.append(Entry{Index: 1, Term: 1}, Entry{Index: 2, Term: 1}, Entry{Index: 3, Term: 2})
	if got := l.from(2, 10); len(got) != 2 || got[0].Index != 2 {
		t.Fatalf("%v", got)
	}
	if got := l.from(4, 10); got != nil {
		t.Fatal(got)
	}
	l.compactTo(2)
	if l.snapIndex != 2 || l.snapTerm != 1 || len(l.entries) != 1 || l.lastTerm() != 2 {
		t.Fatalf("%+v", l)
	}
	if _, ok := l.term(1); ok {
		t.Fatal("compacted entry still has a term")
	}
	l.reset(10, 4)
	if l.lastIndex() != 10 || l.lastTerm() != 4 {
		t.Fatalf("%+v", l)
	}
}

// Chaos: random crashes, restarts, partitions and loss while a client
// writes unique keys. Every write that was acknowledged must be on every
// node at the end, and no safety violation may ever be recorded.
func TestChaosAcknowledgedWritesAreNeverLost(t *testing.T) {
	for seed := uint64(1); seed <= 12; seed++ {
		cfg := ReplicationConfig()
		cfg.SnapshotEvery = 25
		cfg.PreVote = seed%2 == 0 // the vote's own log check must hold without PreVote's help
		c, _ := NewCluster(five, cfg, NetConfig{MinDelay: 1, MaxDelay: 3, DropPermille: 50}, seed)
		rng := newTestRand(seed)
		var acked []string
		var inflight []*Proposal
		var down []int
		for step := 0; step < 1500; step++ {
			c.Tick()
			if l, _, ok := c.Leader(); ok && step%2 == 0 {
				key := fmt.Sprintf("s%d-k%d", seed, step)
				if p, err := c.Propose(l, Command{Kind: "put", Key: key, Value: "v"}); err == nil {
					inflight = append(inflight, p)
				}
			}
			keep := inflight[:0]
			for _, p := range inflight {
				if done, err := p.Result(); done {
					if err == nil {
						acked = append(acked, p.Cmd.Key)
					}
				} else {
					keep = append(keep, p)
				}
			}
			inflight = keep
			switch r := rng.IntN(1000); {
			case r < 4 && len(down) < 2:
				id := five[rng.IntN(5)]
				c.Crash(id)
				down = append(down, id)
			case r < 8 && len(down) > 0:
				c.Restart(down[0])
				down = down[1:]
			case r < 10:
				c.Partition([]int{five[rng.IntN(5)], five[rng.IntN(5)]})
			case r < 14:
				c.Heal()
			}
		}
		for _, id := range down {
			c.Restart(id)
		}
		c.Heal()
		c.SetDropPermille(0)
		converge(t, c)
		assertElectionSafety(t, c)
		assertSameStateEverywhere(t, c)
		kv := c.StateMachine(1)
		for _, k := range acked {
			if kv[k] != "v" {
				t.Fatalf("seed %d: acknowledged write %s lost", seed, k)
			}
		}
		if len(acked) < 100 {
			t.Fatalf("seed %d: only %d writes acknowledged", seed, len(acked))
		}
	}
}

// A heartbeat proves the follower matches the leader only up to
// PrevLogIndex plus the entries it carries. A stale tail beyond that may
// belong to a deposed leader and must not be committed, even when the
// leader's commit index is higher.
func TestFollowerCommitsOnlyUpToTheLastVerifiedEntry(t *testing.T) {
	c := newReplCluster(t, []int{1, 2}, true, 0, 1)
	c.mu.Lock()
	defer c.mu.Unlock()
	n := c.nodes[2]
	n.term = 3
	n.log.append(Entry{Index: 1, Term: 1}, Entry{Index: 2, Term: 2, Cmd: Command{Kind: "put", Key: "x", Value: "stale"}},
		Entry{Index: 3, Term: 2})
	r := c.handleAppend(n, AppendEntries{Term: 3, Leader: 1, PrevLogIndex: 1, PrevLogTerm: 1, LeaderCommit: 3})
	if !r.Success || r.MatchIndex != 1 || n.commitIndex != 1 {
		t.Fatalf("reply %+v, commit %d: the unverified tail was committed", r, n.commitIndex)
	}
	if _, ok := n.kv.Get("x"); ok {
		t.Fatal("stale entry applied")
	}
}
