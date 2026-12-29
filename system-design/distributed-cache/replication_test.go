// Unit tests for the cluster mode: replication.go, coordinator.go and
// clusterclient.go. Sync versus async replication, the stale read after a
// primary crash with async, failover with promotion, leases and epoch
// fencing, removal and rejoin, warm and cold joins.
//
// Author: Animesh Kumar Dubey

package dcache

import (
	"errors"
	"fmt"
	"strings"
	"sync"
	"testing"
	"time"
)

type testCluster struct {
	clk    *FakeClock
	nodes  map[string]*Node
	coord  *Coordinator
	client *ClusterClient
}

func newTestCluster(t *testing.T, mode ReplicationMode, rf int, fencing bool, names ...string) *testCluster {
	t.Helper()
	tc := &testCluster{clk: NewFakeClock(t0), nodes: map[string]*Node{}}
	members := map[string]Member{}
	for _, n := range names {
		tc.nodes[n] = NewNode(n, 1000, tc.clk)
		members[n] = tc.nodes[n]
	}
	for _, n := range names {
		peers := map[string]Replicator{}
		for _, p := range names {
			if p != n {
				peers[p] = tc.nodes[p]
			}
		}
		tc.nodes[n].ConfigureCluster(ClusterNodeConfig{Peers: peers, DisableFencing: !fencing})
	}
	tc.coord = NewCoordinator(CoordinatorConfig{Replication: rf, Mode: mode, Clock: tc.clk}, members)
	tc.coord.Publish()
	tc.client = tc.newClient(t)
	return tc
}

func (tc *testCluster) newClient(t *testing.T) *ClusterClient {
	t.Helper()
	apis := map[string]ClusterNodeAPI{}
	for n, node := range tc.nodes {
		apis[n] = node
	}
	c, err := NewClusterClient(ClusterClientConfig{
		MapSource: func() (ClusterMap, error) { return tc.coord.Map(), nil },
		Nodes:     apis, Clock: tc.clk, Versions: NewCounter(0), RefreshEvery: time.Second,
	})
	if err != nil {
		t.Fatal(err)
	}
	return c
}

// keyOn returns a key whose primary is p and first replica is r.
func keyOn(m ClusterMap, p, r string) string {
	for i := 0; ; i++ {
		k := fmt.Sprintf("key-%d", i)
		if o := m.Owners(k); o[0] == p && (r == "" || o[1] == r) {
			return k
		}
	}
}

func TestSyncWriteIsOnTheReplicaBeforeTheAck(t *testing.T) {
	tc := newTestCluster(t, Sync, 2, true, "a", "b", "c")
	k := keyOn(tc.coord.Map(), "a", "b")
	if err := tc.client.SetAt(k, "v1", 1, 0); err != nil {
		t.Fatal(err)
	}
	if r, _ := tc.nodes["b"].Get(k, 0); r.Status != Hit || r.Value != "v1" {
		t.Fatalf("replica has %+v", r)
	}
	if tc.nodes["c"].Store().Stats().Keys != 0 {
		t.Fatal("a non-owner got the key")
	}
}

func TestAsyncWriteReachesTheReplicaOnlyAtTheFlush(t *testing.T) {
	tc := newTestCluster(t, Async, 2, true, "a", "b", "c")
	k := keyOn(tc.coord.Map(), "a", "b")
	_ = tc.client.SetAt(k, "v1", 1, 0)
	if r, _ := tc.nodes["b"].Get(k, 0); r.Status != Miss {
		t.Fatalf("replica already has %+v", r)
	}
	if st := tc.nodes["a"].ReplStats(); st.Outbox != 1 {
		t.Fatalf("outbox %d", st.Outbox)
	}
	if n := tc.nodes["a"].FlushReplication(); n != 1 {
		t.Fatalf("flushed %d", n)
	}
	if r, _ := tc.nodes["b"].Get(k, 0); r.Value != "v1" || tc.nodes["a"].ReplStats().Outbox != 0 {
		t.Fatalf("replica has %+v", r)
	}
}

// The anomaly async replication allows: an acknowledged invalidation is
// lost with the primary, and the promoted replica serves the old value.
// Sync replication does not lose it.
func TestStaleReadAfterPrimaryCrashWithAsyncButNotSync(t *testing.T) {
	for _, mode := range []ReplicationMode{Async, Sync} {
		tc := newTestCluster(t, mode, 2, true, "a", "b", "c")
		k := keyOn(tc.coord.Map(), "a", "b")
		_ = tc.client.SetAt(k, "row v1", 1, time.Minute)
		tc.nodes["a"].FlushReplication()
		_ = tc.client.DeleteAt(k, 2) // the row was updated to version 2
		// a crashes before its next flush; the coordinator removes it 2 s
		// later, when its lease has ended too.
		tc.nodes["a"].SetDown(true)
		tc.clk.Advance(2 * time.Second)
		tc.coord.Tick(func(n string) MemberState {
			if n == "a" {
				return Dead
			}
			return Alive
		})
		_ = tc.client.Refresh()
		if o := tc.client.Owners(k); o[0] != "b" {
			t.Fatalf("%v: b not promoted, owners %v", mode, o)
		}
		r, err := tc.client.GetEntry(k)
		switch {
		case err != nil:
			t.Fatal(err)
		case mode == Async && (r.Status != Hit || r.Version != 1):
			t.Fatalf("async: expected the stale v1, got %+v", r)
		case mode == Sync && r.Status != Miss:
			t.Fatalf("sync: expected the delete to survive, got %+v", r)
		}
	}
}

func TestSyncWriteFailsWhileTheReplicaIsDownButTheDeleteStillLands(t *testing.T) {
	tc := newTestCluster(t, Sync, 2, true, "a", "b", "c")
	k := keyOn(tc.coord.Map(), "a", "b")
	_ = tc.client.SetAt(k, "v1", 1, 0)
	tc.nodes["b"].SetDown(true)
	if err := tc.client.SetAt(k, "v2", 2, 0); !errors.Is(err, ErrReplicaUnavailable) {
		t.Fatalf("err %v", err)
	}
	// A delete falls back to every owner that answers; a still has it.
	if err := tc.client.DeleteAt(k, 3); err != nil {
		t.Fatal(err)
	}
	if r, _ := tc.nodes["a"].Get(k, 0); r.Status != Miss {
		t.Fatalf("a still serves %+v", r)
	}
	if tc.client.Stats().FallbackInvalidations != 1 {
		t.Fatalf("stats %+v", tc.client.Stats())
	}
}

func TestDeleteFallsBackToTheReplicaWhenThePrimaryIsDown(t *testing.T) {
	tc := newTestCluster(t, Async, 2, true, "a", "b", "c")
	k := keyOn(tc.coord.Map(), "a", "b")
	_ = tc.client.SetAt(k, "v1", 1, 0)
	tc.nodes["a"].FlushReplication()
	tc.nodes["a"].SetDown(true)
	if err := tc.client.DeleteAt(k, 2); err != nil {
		t.Fatal(err)
	}
	if r, _ := tc.nodes["b"].Get(k, 0); r.Status != Miss {
		t.Fatalf("replica still serves %+v", r)
	}
	// Reads fail over to b and see the delete.
	if _, ok, err := tc.client.Get(k); ok || err != nil {
		t.Fatalf("ok %v err %v", ok, err)
	}
}

func TestWritesAreRefusedWithTheRightReason(t *testing.T) {
	tc := newTestCluster(t, Async, 2, true, "a", "b", "c")
	k := keyOn(tc.coord.Map(), "a", "b")
	if err := tc.nodes["b"].ClusterSet(k, "v", 1, 0, 1); !errors.Is(err, ErrNotPrimary) {
		t.Fatalf("not primary: %v", err)
	}
	if err := tc.nodes["a"].ClusterSet(k, "v", 1, 0, 0); !errors.Is(err, ErrStaleEpoch) {
		t.Fatalf("stale epoch: %v", err)
	}
	if err := tc.nodes["a"].ClusterSet(k, "v", 1, 0, 9); !errors.Is(err, ErrNotPrimary) {
		t.Fatalf("node behind: %v", err)
	}
	tc.clk.Advance(1500 * time.Millisecond) // the lease is 1.5 s
	if err := tc.nodes["a"].ClusterSet(k, "v", 1, 0, 1); !errors.Is(err, ErrLeaseExpired) {
		t.Fatalf("lease: %v", err)
	}
	tc.coord.Publish() // renews every lease
	if err := tc.nodes["a"].ClusterSet(k, "v", 1, 0, 1); err != nil {
		t.Fatal(err)
	}
	if err := NewNode("x", 1, tc.clk).ClusterSet(k, "v", 1, 0, 1); !errors.Is(err, ErrNotPrimary) {
		t.Fatalf("no map: %v", err)
	}
	st := tc.nodes["a"].ReplStats()
	if st.StaleEpoch != 1 || st.NotPrimary != 1 || st.LeaseExpired != 1 || st.ClusterWrites != 1 {
		t.Fatalf("stats %+v", st)
	}
}

func TestClientRefreshesItsMapAndRetriesAfterAFailover(t *testing.T) {
	tc := newTestCluster(t, Sync, 2, true, "a", "b", "c")
	k := keyOn(tc.coord.Map(), "a", "b")
	tc.nodes["a"].SetDown(true)
	tc.clk.Advance(2 * time.Second)
	_ = tc.client.Refresh() // just before the removal
	tc.coord.Tick(func(n string) MemberState { return map[bool]MemberState{true: Dead}[n == "a"] })
	// The client still has epoch 1 and routes to a: the write fails over
	// nothing (a is down), so it reports the error; its next periodic
	// refresh picks up epoch 2.
	if err := tc.client.SetAt(k, "v", 1, 0); !errors.Is(err, ErrNodeDown) {
		t.Fatalf("err %v", err)
	}
	tc.clk.Advance(time.Second)
	tc.coord.Publish()
	if err := tc.client.SetAt(k, "v", 1, 0); err != nil {
		t.Fatal(err)
	}
	if tc.client.Map().Epoch != 2 {
		t.Fatalf("epoch %d", tc.client.Map().Epoch)
	}
	// A client with an old map is told by the node and retries at once.
	old := tc.newClient(t)
	tc.coord.remove("c")
	tc.coord.Publish()
	k2 := keyOn(tc.coord.Map(), "b", "")
	if err := old.SetAt(k2, "v", 1, 0); err != nil {
		t.Fatal(err)
	}
	if st := old.Stats(); st.Retries != 1 || st.Refreshes != 2 {
		t.Fatalf("stats %+v", st)
	}
}

// The old primary of a partition must not take writes once it has been
// replaced: its lease runs out before the coordinator can declare it
// dead, and the promoted replica rejects its replication batches.
func TestEpochFencingStopsTheOldPrimary(t *testing.T) {
	tc := newTestCluster(t, Sync, 2, true, "a", "b", "c")
	stale := tc.newClient(t) // keeps routing with epoch 1
	k := keyOn(tc.coord.Map(), "a", "b")
	_ = stale.SetAt(k, "v1", 1, 0)
	// a is cut off from the coordinator (it is alive and clients with the
	// old map can still reach it). Its lease runs out first; 2 s later
	// the failure detector says dead and b is promoted.
	cut := map[string]Member{}
	for n, node := range tc.nodes {
		cut[n] = node
	}
	stale.cfg.RefreshEvery = time.Hour // only errors make it refresh
	tc.coord.members["a"] = unreachable{}
	tc.clk.Advance(2 * time.Second)
	tc.coord.Tick(func(n string) MemberState { return map[bool]MemberState{true: Dead}[n == "a"] })
	if err := stale.SetAt(k, "v2 via old primary", 2, 0); err != nil {
		// The stale client retried with the new map and wrote to b.
		t.Fatalf("err %v", err)
	}
	if st := tc.nodes["a"].ReplStats(); st.LeaseExpired != 1 || st.ClusterWrites != 1 {
		t.Fatalf("old primary stats %+v", st)
	}
	if r, _ := tc.nodes["b"].Get(k, 0); r.Value != "v2 via old primary" {
		t.Fatalf("b has %+v", r)
	}
	// Even with a valid lease (a clock that drifted, say), the promoted
	// replica refuses the old epoch and the old primary steps down.
	tc.nodes["a"].cluster.mu.Lock()
	tc.nodes["a"].cluster.leaseUntil = tc.clk.Now().Add(time.Hour)
	tc.nodes["a"].cluster.mu.Unlock()
	if err := tc.nodes["a"].ClusterSet(k, "v3", 3, 0, 1); !errors.Is(err, ErrFenced) {
		t.Fatalf("err %v", err)
	}
	// When the partition heals, a learns it was removed and empties itself.
	tc.coord.members["a"] = cut["a"]
	_ = tc.nodes["a"].ApplyMap(tc.coord.Map(), time.Second)
	if st := tc.nodes["a"].ReplStats(); st.Wiped != 1 || tc.nodes["a"].Store().Stats().Keys != 0 {
		t.Fatalf("old primary not wiped: %+v", st)
	}
}

type unreachable struct{}

func (unreachable) ApplyMap(ClusterMap, time.Duration) error     { return ErrNodeDown }
func (unreachable) HandOff(string, ClusterMap, int) (int, error) { return 0, ErrNodeDown }

// Without fencing the same partition gives two primaries for one key:
// the old one acknowledges a write the rest of the cluster never sees.
func TestWithoutFencingAPartitionGivesTwoPrimaries(t *testing.T) {
	tc := newTestCluster(t, Async, 2, false, "a", "b", "c")
	stale := tc.newClient(t)
	stale.cfg.RefreshEvery = time.Hour // it never looks at the map again
	k := keyOn(tc.coord.Map(), "a", "b")
	tc.coord.members["a"] = unreachable{}
	tc.clk.Advance(2 * time.Second)
	tc.coord.Tick(func(n string) MemberState { return map[bool]MemberState{true: Dead}[n == "a"] })
	_ = tc.client.Refresh()
	if err := tc.client.SetAt(k, "new primary b", 5, 0); err != nil {
		t.Fatal(err)
	}
	if err := stale.SetAt(k, "old primary a", 6, 0); err != nil {
		t.Fatalf("old primary refused: %v", err)
	}
	ra, _ := tc.nodes["a"].Get(k, 0)
	rb, _ := tc.nodes["b"].Get(k, 0)
	if ra.Value != "old primary a" || rb.Value != "new primary b" {
		t.Fatalf("a %+v b %+v", ra, rb)
	}
}

func TestRejoinedNodeStartsEmpty(t *testing.T) {
	tc := newTestCluster(t, Sync, 2, true, "a", "b", "c")
	k := keyOn(tc.coord.Map(), "a", "b")
	_ = tc.client.SetAt(k, "v1", 1, 0)
	// a is partitioned, removed, and re-added before it ever hears of the
	// removal: the Joined epoch tells it to drop what it held.
	tc.coord.members["a"] = unreachable{}
	tc.clk.Advance(2 * time.Second)
	tc.coord.Tick(func(n string) MemberState { return map[bool]MemberState{true: Dead}[n == "a"] })
	if _, err := tc.coord.Join("a", tc.nodes["a"], JoinOptions{}); err != nil {
		t.Fatal(err)
	}
	if tc.nodes["a"].Store().Stats().Keys != 0 || tc.coord.Map().Epoch != 3 {
		t.Fatalf("keys %d epoch %d", tc.nodes["a"].Store().Stats().Keys, tc.coord.Map().Epoch)
	}
	if got := len(tc.coord.Events); got != 3 || tc.coord.Events[2].Change != "join-cold" {
		t.Fatalf("events %+v", tc.coord.Events)
	}
}

func TestWarmJoinHandsOffTheNewNodesKeys(t *testing.T) {
	for _, warm := range []bool{false, true} {
		tc := newTestCluster(t, Sync, 2, true, "a", "b", "c")
		for i := 0; i < 300; i++ {
			_ = tc.client.SetAt(fmt.Sprintf("key-%d", i), "v", 1, 0)
		}
		d := NewNode("d", 1000, tc.clk)
		peers := map[string]Replicator{}
		for n, node := range tc.nodes {
			peers[n] = node
			node.AddPeer("d", d)
		}
		d.ConfigureCluster(ClusterNodeConfig{Peers: peers})
		sent, err := tc.coord.Join("d", d, JoinOptions{Warm: warm})
		if err != nil {
			t.Fatal(err)
		}
		tc.nodes["d"] = d
		tc.client.AddNode("d", d)
		_ = tc.client.Refresh()
		owned, hits := 0, 0
		for i := 0; i < 300; i++ {
			k := fmt.Sprintf("key-%d", i)
			for _, o := range tc.client.Owners(k) {
				if o == "d" {
					owned++
				}
			}
			if _, ok, _ := tc.client.Get(k); ok {
				hits++
			}
		}
		switch {
		case warm && (sent != owned || hits != 300):
			t.Fatalf("warm: sent %d of %d owned, hits %d", sent, owned, hits)
		case !warm && (sent != 0 || hits == 300 || owned == 0):
			t.Fatalf("cold: sent %d, hits %d", sent, hits)
		}
	}
}

func TestReplicationIsIdempotentAndRejectsOldEpochs(t *testing.T) {
	tc := newTestCluster(t, Async, 2, true, "a", "b", "c")
	op := []ReplOp{{Key: "k", Entry: Entry{Value: "v2", Version: 2}}}
	for i := 0; i < 2; i++ {
		if err := tc.nodes["b"].Replicate(1, op); err != nil {
			t.Fatal(err)
		}
	}
	_ = tc.nodes["b"].Replicate(1, []ReplOp{{Key: "k", Entry: Entry{Value: "v1", Version: 1}}}) // reordered
	if r, _ := tc.nodes["b"].Get("k", 0); r.Value != "v2" {
		t.Fatalf("got %+v", r)
	}
	if err := tc.nodes["b"].ApplyMap(ClusterMap{Epoch: 5, Members: []string{"b"}, Replication: 1}, time.Second); err != nil {
		t.Fatal(err)
	}
	if err := tc.nodes["b"].Replicate(4, op); !errors.Is(err, ErrStaleEpoch) {
		t.Fatalf("err %v", err)
	}
	if err := tc.nodes["b"].ApplyMap(tc.coord.Map(), time.Second); !errors.Is(err, ErrStaleEpoch) {
		t.Fatalf("older map accepted: %v", err)
	}
}

func TestAsyncOutboxKeepsFailedBatchesAndIsBounded(t *testing.T) {
	tc := newTestCluster(t, Async, 2, true, "a", "b", "c")
	k := keyOn(tc.coord.Map(), "a", "b")
	_ = tc.client.SetAt(k, "v1", 1, 0)
	tc.nodes["b"].SetDown(true)
	if n := tc.nodes["a"].FlushReplication(); n != 0 || tc.nodes["a"].ReplStats().Outbox != 1 {
		t.Fatalf("shipped %d outbox %d", n, tc.nodes["a"].ReplStats().Outbox)
	}
	tc.nodes["b"].SetDown(false)
	if n := tc.nodes["a"].FlushReplication(); n != 1 {
		t.Fatalf("shipped %d after recovery", n)
	}
	cs := &tc.nodes["a"].cluster
	for i := 0; i < OutboxLimit+5; i++ {
		cs.enqueue("a", "b", ReplOp{Key: "x"})
	}
	if st := tc.nodes["a"].ReplStats(); st.Outbox != OutboxLimit || st.OutboxDropped != 5 {
		t.Fatalf("outbox %d dropped %d", st.Outbox, st.OutboxDropped)
	}
}

// With Async nothing reaches a replica unless somebody flushes; in a real
// node that is this loop.
func TestReplicationLoopFlushesUntilStopped(t *testing.T) {
	tc := newTestCluster(t, Async, 2, true, "a", "b", "c")
	k := keyOn(tc.coord.Map(), "a", "b")
	stop := tc.nodes["a"].StartReplicationLoop(time.Millisecond)
	defer stop()
	_ = tc.client.SetAt(k, "v1", 1, 0)
	deadline := time.Now().Add(20 * time.Second)
	for {
		if r, _ := tc.nodes["b"].Get(k, 0); r.Status == Hit {
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("the loop never flushed")
		}
		time.Sleep(time.Millisecond)
	}
	stop()
	stop() // calling it twice is fine
}

func TestOutboxIsBoundedInBytes(t *testing.T) {
	tc := newTestCluster(t, Async, 2, true, "a", "b", "c")
	a, k := tc.nodes["a"], keyOn(tc.coord.Map(), "a", "b")
	v := strings.Repeat("x", MaxValueBytes)
	for i := uint64(1); i <= 70; i++ {
		if err := a.ClusterSet(k, v, i, 0, 1); err != nil {
			t.Fatal(err)
		}
	}
	st := a.ReplStats()
	if st.OutboxBytes > OutboxBytesLimit || st.Outbox != 63 || st.OutboxDropped != 7 {
		t.Fatalf("outbox %d ops, %d bytes, dropped %d", st.Outbox, st.OutboxBytes, st.OutboxDropped)
	}
	a.FlushReplication()
	if r, _ := tc.nodes["b"].Get(k, 0); r.Version != 70 || a.ReplStats().OutboxBytes != 0 {
		t.Fatalf("b has version %d, stats %+v", r.Version, a.ReplStats())
	}
}

// A write that began before the node was removed must not leave an entry
// behind that a later flush would send under the new epoch.
func TestNothingIsQueuedByOrForARemovedNode(t *testing.T) {
	tc := newTestCluster(t, Async, 2, true, "a", "b", "c")
	cs := &tc.nodes["a"].cluster
	_ = tc.nodes["a"].ApplyMap(ClusterMap{Epoch: 2, Members: []string{"b", "c"}, Replication: 2}, 0)
	cs.enqueue("a", "b", ReplOp{Key: "x"})
	cs.enqueue("b", "z", ReplOp{Key: "x"})
	if st := tc.nodes["a"].ReplStats(); st.Outbox != 0 || len(cs.outbox) != 0 {
		t.Fatalf("stats %+v", st)
	}
}

// Run with -race: the epoch in the refusal was read after the unlock.
func TestReplicateWhileTheMapChanges(t *testing.T) {
	tc := newTestCluster(t, Async, 2, true, "a", "b", "c")
	m, b := tc.coord.Map(), tc.nodes["b"]
	var wg sync.WaitGroup
	wg.Add(2)
	go func() {
		defer wg.Done()
		for i := 0; i < 500; i++ {
			m2 := m
			m2.Epoch = uint64(2 + i)
			_ = b.ApplyMap(m2, time.Second)
		}
	}()
	go func() {
		defer wg.Done()
		for i := 0; i < 500; i++ {
			_ = b.Replicate(0, nil)
		}
	}()
	wg.Wait()
}

// A dead member that still answers gives its lease back, so its replica
// is promoted in the same round.
func TestReachableDeadMemberIsReplacedAtOnce(t *testing.T) {
	tc := newTestCluster(t, Sync, 2, true, "a", "b", "c")
	tc.coord.Tick(dead("a"))
	if m := tc.coord.Map(); m.Epoch != 2 || len(m.Members) != 2 {
		t.Fatalf("map %+v", m)
	}
	if st := tc.nodes["a"].ReplStats(); st.Wiped != 1 {
		t.Fatalf("a was not told: %+v", st)
	}
}

func dead(name string) func(string) MemberState {
	return func(n string) MemberState {
		if n == name {
			return Dead
		}
		return Alive
	}
}

// While the coordinator waits for a dead member's lease to end, it does
// not renew it; if the member turns out to be alive, it stays.
func TestMemberThatComesBackBeforeItsLeaseEndsStays(t *testing.T) {
	tc := newTestCluster(t, Sync, 2, true, "a", "b", "c")
	k := keyOn(tc.coord.Map(), "a", "b")
	tc.nodes["a"].SetDown(true)
	tc.clk.Advance(time.Second)
	if missed := tc.coord.Tick(dead("a")); len(missed) != 1 || missed[0] != "a" || tc.coord.Map().Epoch != 1 {
		t.Fatalf("missed %v, epoch %d", missed, tc.coord.Map().Epoch)
	}
	tc.nodes["a"].SetDown(false)
	if missed := tc.coord.Tick(func(string) MemberState { return Alive }); len(missed) != 0 {
		t.Fatalf("missed %v", missed)
	}
	if err := tc.client.SetAt(k, "v", 1, 0); err != nil {
		t.Fatal(err)
	}
}

// lostAnswer applies the map but the answer never arrives.
type lostAnswer struct{ *Node }

func (l lostAnswer) ApplyMap(m ClusterMap, lease time.Duration) error {
	if err := l.Node.ApplyMap(m, lease); err != nil {
		return err
	}
	return fmt.Errorf("%w: %w", ErrNodeDown, errNoAnswer)
}

// A renewal whose answer was lost may have given the node its lease, so
// the coordinator counts it.
func TestLeaseCountsWhenOnlyTheAnswerWasLost(t *testing.T) {
	tc := newTestCluster(t, Async, 2, true, "a", "b", "c")
	k := keyOn(tc.coord.Map(), "a", "b")
	tc.clk.Advance(time.Second)
	tc.coord.members["a"] = lostAnswer{tc.nodes["a"]}
	tc.coord.Publish()
	tc.coord.members["a"] = unreachable{}
	tc.clk.Advance(time.Second)
	tc.coord.Tick(dead("a"))
	if err := tc.nodes["a"].ClusterSet(k, "v", 1, 0, 1); err != nil || tc.coord.Map().Epoch != 1 {
		t.Fatalf("a: %v, epoch %d (a's lease still runs)", err, tc.coord.Map().Epoch)
	}
	tc.clk.Advance(500 * time.Millisecond)
	tc.coord.Tick(dead("a"))
	if err := tc.nodes["a"].ClusterSet(k, "v", 2, 0, 1); !errors.Is(err, ErrLeaseExpired) || tc.coord.Map().Epoch != 2 {
		t.Fatalf("a: %v, epoch %d", err, tc.coord.Map().Epoch)
	}
}

func TestClusterClientSetAndDeleteNeedVersions(t *testing.T) {
	tc := newTestCluster(t, Sync, 2, true, "a", "b", "c")
	cl, err := NewClusterClient(ClusterClientConfig{MapSource: func() (ClusterMap, error) { return tc.coord.Map(), nil }})
	if err != nil {
		t.Fatal(err)
	}
	if cl.Set("k", "v", 0) == nil || cl.Delete("k") == nil {
		t.Fatal("a write without a version was accepted")
	}
}

func TestMissedInvalidationsAreBoundedAndForgottenWithTheNode(t *testing.T) {
	tc := newTestCluster(t, Sync, 2, true, "a", "b", "c")
	k := keyOn(tc.coord.Map(), "a", "b")
	for i := 0; i < maxMissed; i++ {
		if !tc.client.remember("a", "other-"+key(i), 2) {
			t.Fatalf("refused after %d", i)
		}
	}
	if !tc.client.remember("a", "other-"+key(0), 3) {
		t.Fatal("a key it already remembers needs no room")
	}
	// It cannot promise to repeat one more delete, so it says so.
	tc.nodes["a"].SetDown(true)
	if err := tc.client.DeleteAt(k, 2); !errors.Is(err, ErrNodeDown) {
		t.Fatalf("err %v", err)
	}
	tc.clk.Advance(2 * time.Second)
	tc.coord.Tick(dead("a"))
	_ = tc.client.Refresh()
	if n := tc.client.Stats().MissedInvalidations; n != 0 {
		t.Fatalf("%d left for a node that is gone", n)
	}
	// Over an old map the delivery is refused; the client refreshes.
	tc.client.remember("b", "x", 2)
	tc.coord.remove("c")
	tc.coord.Publish()
	kb := keyOn(tc.coord.Map(), "b", "")
	_, _, _ = tc.client.Get(kb)
	if _, _, err := tc.client.Get(kb); err != nil || tc.client.Stats().MissedInvalidations != 0 {
		t.Fatalf("err %v, stats %+v", err, tc.client.Stats())
	}
}
