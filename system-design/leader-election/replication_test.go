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
	// A snapshot on demand covers everything applied so far.
	if at := c.Snapshot(slow); at != c.Status(slow).LastApplied || c.Status(slow).SnapshotIndex != at {
		t.Fatalf("manual snapshot at %d: %+v", at, c.Status(slow))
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

// fill proposes k writes at once on the current leader and waits until
// every live node has applied them.
func fill(t *testing.T, c *Cluster, k int) {
	t.Helper()
	id, _ := elect(t, c)
	var last *Proposal
	for i := 0; i < k; i++ {
		p, err := c.Propose(id, Command{Kind: "put", Key: fmt.Sprint("fill", i%50), Value: "v"})
		if err != nil {
			t.Fatal(err)
		}
		last = p
	}
	// Until the last one commits, every node agrees on an old commit index,
	// which converge alone would take for "done".
	if done, err := c.Await(last, 2000); !done || err != nil {
		t.Fatalf("filling the log: %v %v", done, err)
	}
	converge(t, c)
}

// A new leader once took "no answer from this peer yet" for "this peer has
// nothing" and sent every follower the log from entry 1, 64 entries per
// heartbeat (or a snapshot). With 900 entries nothing committed for 56 more
// ticks after it had won.
func TestNewLeaderDoesNotResendItsWholeLog(t *testing.T) {
	for _, snapshotEvery := range []int{0, 100} {
		for seed := uint64(1); seed <= 5; seed++ {
			cfg := ReplicationConfig()
			cfg.SnapshotEvery = snapshotEvery
			c, _ := NewCluster(five, cfg, NetConfig{MinDelay: 1, MaxDelay: 3}, seed)
			fill(t, c, 900)
			old, _ := elect(t, c)
			c.Crash(old)
			id, _ := elect(t, c)
			won := c.Now()
			if !c.RunUntil(500, func() bool { return c.Ready(id) }) || c.Now()-won > 10 {
				t.Errorf("snapshot every %d, seed %d: first commit %d ticks after winning, want about one round trip", snapshotEvery, seed, c.Now()-won)
			}
			if sent := c.Counters(id).SnapshotsSent; sent != 0 {
				t.Errorf("seed %d: %d snapshots sent to followers that have everything", seed, sent)
			}
		}
	}
}

// Whatever does not fit in one message goes out as soon as the follower has
// answered. It once waited for the next heartbeat, here 50 ticks away.
func TestABurstDoesNotWaitForTheNextHeartbeat(t *testing.T) {
	cfg := ReplicationConfig()
	cfg.ElectionTimeoutMin, cfg.ElectionTimeoutMax, cfg.HeartbeatInterval = 150, 300, 50
	c, _ := NewCluster(five, cfg, NetConfig{MinDelay: 1, MaxDelay: 3}, 1)
	id, _ := elect(t, c)
	c.RunUntil(100, func() bool { return c.Ready(id) })
	var last *Proposal
	for i := 0; i < 200; i++ { // four messages of at most 64 entries
		last, _ = c.Propose(id, Command{Kind: "put", Key: fmt.Sprint("k", i), Value: "v"})
	}
	start := c.Now()
	if done, err := c.Await(last, 500); !done || err != nil || c.Now()-start > 4*7 {
		t.Fatalf("200 writes took %d ticks (%v %v), want at most four round trips", c.Now()-start, done, err)
	}
}

// An entry that a newer leader overwrote on one node may still commit: here
// the newer leader dies before its own entry commits, and a node that kept
// the old entry wins. Reporting "not committed" when the entry was dropped
// was therefore wrong.
func TestOverwrittenEntryMayStillCommit(t *testing.T) {
	c := newReplCluster(t, five, false, 0, 1)
	put(t, c, "x", "1")
	converge(t, c)
	old, _ := elect(t, c)
	keeper := old%5 + 1
	var rest []int
	for _, id := range five {
		if id != old && id != keeper {
			rest = append(rest, id)
		}
	}
	// The write reaches one follower only.
	c.Partition([]int{old, keeper}, rest)
	p, err := c.Propose(old, Command{Kind: "put", Key: "x", Value: "mine"})
	if err != nil {
		t.Fatal(err)
	}
	c.RunUntil(50, func() bool { return c.Status(keeper).LastLogIndex == p.Index })
	// The other three elect a leader, which then reaches only the old one
	// and overwrites the entry there, without a majority for its own.
	c.RunUntil(500, func() bool { id, _, _ := c.Leader(); return id != old })
	newer, _, _ := c.Leader()
	c.Partition([]int{newer, old}, []int{keeper})
	for _, id := range rest { // stop its no-op from having a majority already
		if id != newer && c.Status(id).LastLogIndex >= p.Index {
			t.Skip("the newer leader's entry spread too fast for this seed")
		}
	}
	if !c.RunUntil(100, func() bool { es := c.LogEntries(old); return es[p.Index-1].Term > p.Term }) {
		t.Fatal("the old leader's entry was not overwritten")
	}
	if done, err := p.Result(); done {
		t.Fatalf("reported %v while the outcome is still open", err)
	}
	c.Crash(newer)
	c.Crash(old)
	c.Heal()
	put(t, c, "y", "1")
	c.Restart(old)
	c.Restart(newer)
	converge(t, c)
	if v := c.StateMachine(old)["x"]; v != "mine" {
		t.Fatalf("x=%q: this run did not commit the old entry", v)
	}
	if done, err := p.Result(); !done || err != nil {
		t.Fatalf("the entry committed, but its proposal says done=%v err=%v", done, err)
	}
	assertSameStateEverywhere(t, c)
}

// A snapshot that covers an old leader's open proposals does not say whether
// they committed, except through the client's session. "Not committed" was
// wrong here: the write is on every node.
func TestProposalCoveredByASnapshotIsNotReportedLost(t *testing.T) {
	cfg := ReplicationConfig()
	cfg.SnapshotEvery = 5
	for seed := uint64(1); seed <= 5; seed++ {
		c, _ := NewCluster(five, cfg, NetConfig{MinDelay: 1, MaxDelay: 3}, seed)
		put(t, c, "a", "1")
		converge(t, c)
		old, _ := elect(t, c)
		plain, _ := c.Propose(old, Command{Kind: "put", Key: "plain", Value: "v"})
		named, _ := c.Propose(old, Command{Kind: "put", Key: "named", Value: "v", Client: "alice", Seq: 1})
		// Wait until every follower has both writes, then cut the leader off
		// before it hears that they do.
		if !c.RunUntil(20, func() bool {
			for _, id := range five {
				if c.Status(id).LastLogIndex < named.Index {
					return false
				}
			}
			d, _ := plain.Result()
			return !d
		}) {
			continue // committed already with this seed
		}
		c.Partition([]int{old})
		c.RunUntil(500, func() bool { id, _, ok := c.Leader(); return ok && id != old && c.Ready(id) })
		for i := 0; i < 12; i++ {
			put(t, c, fmt.Sprint("later", i), "v")
		}
		c.Heal()
		converge(t, c)
		if kv := c.StateMachine(old); kv["plain"] != "v" || kv["named"] != "v" {
			t.Fatalf("seed %d: the writes should have committed: %v", seed, kv)
		}
		if done, err := plain.Result(); !done || !errors.Is(err, ErrOutcomeUnknown) {
			t.Fatalf("seed %d, no client id: done=%v err=%v", seed, done, err)
		}
		if done, err := named.Result(); !done || err != nil {
			t.Fatalf("seed %d, with a session: done=%v err=%v", seed, done, err)
		}
		return
	}
	t.Fatal("no seed cut the leader off in time")
}

// dropInFlight removes the messages in flight that match (a lost packet at
// a moment the test chooses) and returns how many there were.
func dropInFlight(c *Cluster, match func(Envelope) bool) int {
	c.mu.Lock()
	defer c.mu.Unlock()
	keep, n := []Envelope{}, 0
	for _, e := range c.net.inflight {
		if match(e) {
			n++
		} else {
			keep = append(keep, e)
		}
	}
	c.net.inflight = keep
	return n
}

// One lost snapshot message once cost a healthy leader its job: until the
// snapshot was sent again, a whole election timeout later, the leader sent
// that follower nothing, not even heartbeats, and CheckQuorum counted it as
// gone.
func TestALostSnapshotDoesNotDeposeTheLeader(t *testing.T) {
	cfg := ReplicationConfig()
	cfg.SnapshotEvery = 10
	c, _ := NewCluster([]int{1, 2, 3}, cfg, NetConfig{MinDelay: 1, MaxDelay: 3}, 1)
	put(t, c, "a", "1")
	leader, term := elect(t, c)
	slow, other := leader%3+1, (leader+1)%3+1
	c.Crash(slow)
	for i := 0; i < 30; i++ {
		put(t, c, fmt.Sprint("k", i), "v")
	}
	c.Restart(slow)
	lost := func() bool {
		return dropInFlight(c, func(e Envelope) bool { _, ok := e.Payload.(InstallSnapshot); return ok && e.To == slow }) > 0
	}
	if !c.RunUntil(100, lost) {
		t.Fatal("no snapshot was sent")
	}
	c.Crash(other) // from here on the leader needs the slow node for its quorum
	c.RunUntil(300, func() bool { return c.Status(slow).SnapshotIndex > 0 })
	if id, now, ok := c.Leader(); !ok || id != leader || now != term {
		t.Fatalf("leader %d of term %d was replaced: %d, term %d, %v", leader, term, id, now, ok)
	}
}

func TestSessionsTellARepeatFromABrokenRule(t *testing.T) {
	c := newReplCluster(t, five, true, 0, 1)
	put(t, c, "warm", "up")
	id, _ := elect(t, c)
	send := func(key string, seq uint64) (dup bool, err error) {
		t.Helper()
		p, err := c.Propose(id, Command{Kind: "put", Key: key, Value: "v", Client: "alice", Seq: seq})
		if err != nil {
			return false, err
		}
		if done, _ := c.Await(p, 100); !done {
			t.Fatal("not finished")
		}
		_, err = p.Result()
		return p.Duplicate(), err
	}
	for _, tc := range []struct {
		key     string
		seq     uint64
		dup     bool
		err     error
		applied bool
	}{
		{"zero", 0, false, ErrNoSeq, false}, // once answered "duplicate" and thrown away
		{"two", 2, false, nil, true},
		{"two", 2, true, nil, true},
		{"one", 1, false, ErrStaleSeq, false}, // once answered "duplicate" and thrown away
		{"other", 2, false, ErrSeqReused, false},
		{"three", 3, false, nil, true},
	} {
		dup, err := send(tc.key, tc.seq)
		if dup != tc.dup || !errors.Is(err, tc.err) {
			t.Errorf("%s seq %d: duplicate %v, error %v", tc.key, tc.seq, dup, err)
		}
		if _, ok := c.StateMachine(id)[tc.key]; ok != tc.applied {
			t.Errorf("%s seq %d: applied %v", tc.key, tc.seq, ok)
		}
	}
	if s := c.AppliedSeq(id, "alice"); s != 3 {
		t.Errorf("alice's last sequence number is %d", s)
	}
	if s := c.AppliedSeq(99, "alice"); s != 0 {
		t.Errorf("unknown node: %d", s)
	}
}

// Sessions of clients that stopped writing are dropped after SessionWindow
// entries, at the same log position on every node, also on one that was
// restored from a snapshot. They once stayed for ever.
func TestIdleSessionsExpireTheSameOnEveryNode(t *testing.T) {
	cfg := ReplicationConfig()
	cfg.SnapshotEvery, cfg.SessionWindow = 30, 100
	c, _ := NewCluster(five, cfg, NetConfig{MinDelay: 1, MaxDelay: 3}, 1)
	id, _ := elect(t, c)
	slow := id%5 + 1
	for i := 0; i < 600; i++ {
		if i == 100 {
			c.Crash(slow)
		}
		if i == 500 {
			c.Restart(slow)
		}
		for _, name := range []string{fmt.Sprint("once-", i), "regular"} {
			if _, err := c.Propose(id, Command{Kind: "put", Key: "k", Value: fmt.Sprint(i), Client: name, Seq: uint64(i + 1)}); err != nil {
				t.Fatal(err)
			}
		}
		c.Tick()
	}
	converge(t, c)
	c.mu.Lock()
	defer c.mu.Unlock()
	want := c.nodes[id].kv.sessions
	if len(want) > 110 || want["regular"].Seq != 600 {
		t.Fatalf("%d sessions kept with a window of 100 entries, regular at %d", len(want), want["regular"].Seq)
	}
	for _, n := range c.nodes {
		if !reflect.DeepEqual(n.kv.sessions, want) {
			t.Errorf("node %d keeps %d sessions, node %d %d", n.id, len(n.kv.sessions), id, len(want))
		}
	}
}
