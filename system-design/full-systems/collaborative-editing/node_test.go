// Unit tests for document servers and the cluster: ownership by lease,
// failover without losing acknowledged operations, the ack-before-log bug,
// fencing, permissions on every operation, presence throttling,
// compaction and restore.
//
// Author: Animesh Kumar Dubey
package collab

import (
	"errors"
	"testing"
	"time"
)

func newTestCluster(t *testing.T, cfg ClusterConfig) (*Cluster, *ManualClock) {
	t.Helper()
	clock := NewManualClock(Epoch)
	cfg.Clock = clock
	if cfg.LeaseTTL == 0 {
		cfg.LeaseTTL = 2 * time.Second
	}
	c := NewCluster(cfg)
	if err := c.Create("doc", "alice", "hello"); err != nil {
		t.Fatal(err)
	}
	return c, clock
}

func submitN(t *testing.T, c *Cluster, client string, n int) {
	t.Helper()
	for i := 1; i <= n; i++ {
		node, err := c.Owner("doc")
		if err != nil {
			t.Fatal(err)
		}
		rev, _, _ := node.Read("doc")
		if _, _, err := node.Submit("doc", "alice", client, i, rev, InsertAt(5+rev, 5+rev, "!")); err != nil {
			t.Fatal(err)
		}
	}
}

func TestFailoverKeepsEveryAcknowledgedOp(t *testing.T) {
	c, clock := newTestCluster(t, ClusterConfig{Nodes: 3})
	submitN(t, c, "a", 10)
	owner, _ := c.Owner("doc")
	lost, _ := c.Crash(owner.ID)
	if len(lost) != 0 {
		t.Fatalf("log-before-ack lost %d", len(lost))
	}
	var un *ErrUnavailable
	if _, err := c.Owner("doc"); !errors.As(err, &un) || un.RetryAfter <= 0 {
		t.Fatalf("taken over before the lease expired: %v", err)
	}
	clock.Advance(2 * time.Second)
	n2, err := c.Owner("doc")
	if err != nil || n2.ID == owner.ID {
		t.Fatalf("no new owner: %v", err)
	}
	rev, text, _ := n2.Read("doc")
	if rev != 10 || text != "hello!!!!!!!!!!" {
		t.Fatalf("after failover rev %d %q", rev, text)
	}
	l, _ := n2.Lease("doc")
	if l.Epoch != 2 {
		t.Fatalf("epoch %d", l.Epoch)
	}
	// The client never got the ack of its op 10 and resends it: no double apply.
	if e, dup, err := n2.Submit("doc", "alice", "a", 10, 9, InsertAt(14, 14, "!")); err != nil || !dup || e.Rev != 10 {
		t.Fatalf("resend after failover: %+v %v %v", e, dup, err)
	}
}

func TestAckBeforeLogLosesAcknowledgedOps(t *testing.T) {
	c, clock := newTestCluster(t, ClusterConfig{Nodes: 2, AckBeforeLog: true})
	submitN(t, c, "a", 4)
	c.Tick() // flushes the first 4
	submitN(t, c, "b", 3)
	owner, _ := c.Owner("doc")
	lost, _ := c.Crash(owner.ID)
	if len(lost) != 3 {
		t.Fatalf("lost %d, want the 3 unflushed", len(lost))
	}
	clock.Advance(3 * time.Second)
	n2, _ := c.Owner("doc")
	if rev, _, _ := n2.Read("doc"); rev != 4 {
		t.Fatalf("rev %d after losing 3 acknowledged ops", rev)
	}
	// A client that saw revision 7 now claims a revision the server never had.
	if _, _, err := n2.Submit("doc", "alice", "b", 4, 7, InsertAt(12, 0, "x")); !errors.Is(err, ErrFuture) {
		t.Fatalf("got %v", err)
	}
}

func TestStaleOwnerIsFenced(t *testing.T) {
	c, clock := newTestCluster(t, ClusterConfig{Nodes: 2})
	old, _ := c.Owner("doc")
	oldLease, _ := old.Lease("doc")
	// The old owner pauses (GC, VM migration) past its lease; a new owner
	// takes over and writes.
	clock.Advance(3 * time.Second)
	c.Placement.SetDown(old.ID, true)
	nw, err := c.Owner("doc")
	if err != nil || nw == old {
		t.Fatal(err)
	}
	if _, _, err := nw.Submit("doc", "alice", "x", 1, 0, InsertAt(5, 5, "N")); err != nil {
		t.Fatal(err)
	}
	// The old owner wakes up, still thinks it owns doc, and writes: refused.
	if err := c.Store.Append("doc", oldLease.Epoch, Entry{Rev: 2, Op: InsertAt(6, 0, "O")}); !errors.Is(err, ErrFenced) {
		t.Fatalf("stale epoch accepted: %v", err)
	}
}

func TestPermissionsAreCheckedOnEveryOp(t *testing.T) {
	c, _ := newTestCluster(t, ClusterConfig{Nodes: 1})
	c.Store.SetRole("doc", "bob", RoleEditor)
	c.Store.SetRole("doc", "carol", RoleCommenter)
	c.Store.SetRole("doc", "dave", RoleViewer)
	n, _ := c.Owner("doc")
	if _, _, err := n.Submit("doc", "bob", "b", 1, 0, InsertAt(5, 0, "B")); err != nil {
		t.Fatal(err)
	}
	for _, u := range []string{"carol", "dave", "mallory"} {
		if _, _, err := n.Submit("doc", u, u, 1, 1, InsertAt(6, 0, "x")); !errors.Is(err, ErrForbidden) {
			t.Errorf("%s edited: %v", u, err)
		}
	}
	if _, err := n.AddComment("doc", "carol", 1, 2, "nice"); err != nil {
		t.Fatal(err)
	}
	if _, err := n.AddComment("doc", "dave", 1, 2, "nope"); !errors.Is(err, ErrForbidden) {
		t.Fatal("viewer commented")
	}
	c.Store.SetRole("doc", "bob", RoleViewer)
	if _, _, err := n.Submit("doc", "bob", "b", 2, 1, InsertAt(6, 0, "B")); !errors.Is(err, ErrForbidden) {
		t.Fatalf("downgraded editor still edits: %v", err)
	}
}

func TestPresenceIsThrottledAndCoalesced(t *testing.T) {
	p := NewPresence(100 * time.Millisecond)
	at := Epoch
	sent := 0
	for i := 0; i < 50; i++ { // 50 moves in 500 ms (100 Hz)
		if p.Update("c1", "u", i, at) {
			sent++
		}
		at = at.Add(10 * time.Millisecond)
		sent += len(p.Flush(at))
	}
	if sent > 6 || p.Updates != 50 || p.Sent != sent {
		t.Fatalf("sent %d of %d (counter %d)", sent, p.Updates, p.Sent)
	}
	if all := p.All(); all[0].Pos != 49 {
		t.Fatalf("latest position lost: %+v", all)
	}
}

func TestCompactionMakesOldBaseRevisionsTooOld(t *testing.T) {
	c, _ := newTestCluster(t, ClusterConfig{Nodes: 1, SnapshotEvery: 10, KeepLog: 5})
	submitN(t, c, "a", 25)
	n, _ := c.Owner("doc")
	if _, _, err := n.Submit("doc", "alice", "late", 1, 3, InsertAt(8, 0, "x")); !errors.Is(err, ErrTooOld) {
		t.Fatalf("got %v", err)
	}
	if _, _, err := n.Submit("doc", "alice", "late", 1, 16, InsertAt(21, 0, "x")); err != nil {
		t.Fatalf("recent base rejected: %v", err)
	}
	kept, trimmed := c.Store.LogStats("doc")
	if trimmed != 15 || kept != 11 {
		t.Fatalf("log kept %d after %d", kept, trimmed)
	}
	snap, tail, _ := c.Store.Load("doc")
	if snap.Rev != 20 || len(tail) != 6 {
		t.Fatalf("load: snapshot %d + %d entries", snap.Rev, len(tail))
	}
}

func TestRestoreIsAForwardEdit(t *testing.T) {
	c, _ := newTestCluster(t, ClusterConfig{Nodes: 1})
	submitN(t, c, "a", 3)
	n, _ := c.Owner("doc")
	e, err := n.Restore("doc", "alice", 1)
	if err != nil || e.Rev != 4 {
		t.Fatalf("%+v %v", e, err)
	}
	if _, text, _ := n.Read("doc"); text != "hello!" {
		t.Fatalf("restored %q", text)
	}
}

func TestMoveHandsDocumentOver(t *testing.T) {
	c, _ := newTestCluster(t, ClusterConfig{Nodes: 3})
	submitN(t, c, "a", 3)
	from, _ := c.Owner("doc")
	to := "n1"
	if from.ID == "n1" {
		to = "n2"
	}
	if err := c.Move("doc", to); err != nil {
		t.Fatal(err)
	}
	n, _ := c.Owner("doc")
	if n.ID != to || from.Has("doc") {
		t.Fatal("not moved")
	}
	if rev, _, _ := n.Read("doc"); rev != 3 {
		t.Fatal("lost ops in the move")
	}
}

func TestRebalanceMovesNeighboursOfAHotDocument(t *testing.T) {
	p := NewPlacement("n1", "n2", "n3", "n4")
	load := map[string]float64{"viral": 500}
	for i := 0; i < 40; i++ {
		load[string(rune('a'+i%26))+string(rune('a'+i/26))] = 20
	}
	hotNode := p.Owner("viral")
	moves := p.Rebalance(load, 0.1, 50)
	for _, m := range moves {
		if m.Doc == "viral" {
			t.Fatal("the hot document itself was moved")
		}
	}
	if p.Owner("viral") != hotNode {
		t.Fatal("hot doc moved")
	}
	loads := p.NodeLoads(load)
	if loads[hotNode] != 500 {
		t.Fatalf("hot node still has neighbours: %v", loads)
	}
}
