//go:build regression

// Named bug regressions for the advanced part of the lesson: memory
// limits, replication, fencing, membership and the load-test simulation.
//
// Author: Animesh Kumar Dubey
package regression

import (
	"errors"
	"fmt"
	"strings"
	"testing"
	"time"

	dcache "tutorials/system-design/distributed-cache"
	"tutorials/system-design/distributed-cache/internal/scenarios"
	"tutorials/system-design/distributed-cache/internal/sim"
)

// Bug: a refused update (value too large) left the previous value in
// place, so readers kept getting the old row after the database changed.
func TestRegression_RefusedUpdateLeftTheOldValueServed(t *testing.T) {
	s := dcache.NewMemoryStore(dcache.MemoryConfig{MaxBytes: 1 << 20, PageBytes: 64 << 10}, nil)
	_ = s.Put("k", "old", 1, 0)
	if err := s.Put("k", strings.Repeat("x", 100<<10), 2, 0); !errors.Is(err, dcache.ErrTooLarge) {
		t.Fatalf("err %v", err)
	}
	if e, ok := s.Get("k"); ok {
		t.Fatalf("still serving %q", e.Value)
	}
}

// Bug: with every page owned by the small-value class, larger values were
// refused forever (slab calcification). Automove fixes it.
func TestRegression_CalcifiedSlabsRefusedEveryNewSize(t *testing.T) {
	s := dcache.NewMemoryStore(dcache.MemoryConfig{MaxBytes: 256 << 10, PageBytes: 16 << 10, Automove: true}, nil)
	for i := 0; i < 5000; i++ {
		_ = s.Put(fmt.Sprintf("small%d", i), "v", 1, 0)
	}
	for i := 0; i < 50; i++ {
		if err := s.Put(fmt.Sprintf("big%d", i), strings.Repeat("b", 900), 1, 0); err != nil {
			t.Fatalf("big%d: %v", i, err)
		}
	}
}

type cluster struct {
	clk   *dcache.FakeClock
	nodes map[string]*dcache.Node
	coord *dcache.Coordinator
}

func newCluster(t *testing.T, mode dcache.ReplicationMode) *cluster {
	t.Helper()
	c := &cluster{clk: dcache.NewFakeClock(scenarios.Start), nodes: map[string]*dcache.Node{}}
	members := map[string]dcache.Member{}
	for _, n := range []string{"a", "b", "c"} {
		c.nodes[n] = dcache.NewNode(n, 1000, c.clk)
		members[n] = c.nodes[n]
	}
	for n, node := range c.nodes {
		peers := map[string]dcache.Replicator{}
		for p, other := range c.nodes {
			if p != n {
				peers[p] = other
			}
		}
		node.ConfigureCluster(dcache.ClusterNodeConfig{Peers: peers})
	}
	c.coord = dcache.NewCoordinator(dcache.CoordinatorConfig{Replication: 2, Mode: mode, Clock: c.clk}, members)
	c.coord.Publish()
	return c
}

func (c *cluster) client(t *testing.T, apis map[string]dcache.ClusterNodeAPI) *dcache.ClusterClient {
	t.Helper()
	if apis == nil {
		apis = map[string]dcache.ClusterNodeAPI{}
		for n, node := range c.nodes {
			apis[n] = node
		}
	}
	cl, err := dcache.NewClusterClient(dcache.ClusterClientConfig{
		MapSource: func() (dcache.ClusterMap, error) { return c.coord.Map(), nil }, Nodes: apis, Clock: c.clk,
	})
	if err != nil {
		t.Fatal(err)
	}
	return cl
}

func keyOn(m dcache.ClusterMap, primary, replica string) string {
	return keysOn(m, primary, replica, 1)[0]
}

// keysOn returns n keys whose primary and first replica are the ones given.
func keysOn(m dcache.ClusterMap, primary, replica string, n int) []string {
	var out []string
	for i := 0; len(out) < n; i++ {
		k := fmt.Sprintf("key-%d", i)
		if o := m.Owners(k); o[0] == primary && o[1] == replica {
			out = append(out, k)
		}
	}
	return out
}

// Bug: while a primary was down but not yet removed, a fill for an
// invalidated hot key failed, so every read of that key went to the
// database until the failure detector caught up (the simulation showed the
// database at capacity with replication factor 2).
func TestRegression_HotKeyCouldNotBeRefilledWhileItsPrimaryWasDown(t *testing.T) {
	c := newCluster(t, dcache.Async)
	cl := c.client(t, nil)
	k := keyOn(c.coord.Map(), "a", "b")
	c.nodes["a"].SetDown(true)
	_ = cl.DeleteAt(k, 2)
	if err := cl.SetAt(k, "row v2", 2, time.Minute); err != nil {
		t.Fatalf("fill failed: %v", err)
	}
	if _, ok, _ := cl.Get(k); !ok {
		t.Fatal("next read still misses")
	}
}

// countingNode counts calls that reach a node.
type countingNode struct {
	dcache.ClusterNodeAPI
	calls *int
}

func (n countingNode) Replicate(epoch uint64, ops []dcache.ReplOp) error {
	*n.calls++
	return n.ClusterNodeAPI.Replicate(epoch, ops)
}

func (n countingNode) ClusterDelete(key string, version, epoch uint64) error {
	*n.calls++
	return n.ClusterNodeAPI.ClusterDelete(key, version, epoch)
}

// Bug: when the primary timed out on a delete, the fallback invalidation
// sent the tombstone to it again and waited for a second timeout.
func TestRegression_FallbackInvalidationWaitedTwiceForADeadPrimary(t *testing.T) {
	c := newCluster(t, dcache.Async)
	calls := 0
	apis := map[string]dcache.ClusterNodeAPI{}
	for n, node := range c.nodes {
		apis[n] = node
	}
	apis["a"] = countingNode{c.nodes["a"], &calls}
	cl := c.client(t, apis)
	c.nodes["a"].SetDown(true)
	if err := cl.DeleteAt(keyOn(c.coord.Map(), "a", "b"), 2); err != nil {
		t.Fatal(err)
	}
	if calls != 1 {
		t.Fatalf("the dead primary was asked %d times", calls)
	}
}

// interceptor runs hook before forwarding a replication batch.
type interceptor struct {
	dcache.Replicator
	hook func()
}

func (i interceptor) Replicate(epoch uint64, ops []dcache.ReplOp) error {
	i.hook()
	return i.Replicator.Replicate(epoch, ops)
}

// Bug: a successful flush cleared the whole queue, dropping writes that
// were queued while the batch was in flight.
func TestRegression_FlushDroppedWritesQueuedDuringTheBatch(t *testing.T) {
	c := newCluster(t, dcache.Async)
	ks := keysOn(c.coord.Map(), "a", "b", 2)
	k1, k2 := ks[0], ks[1]
	_ = c.nodes["a"].ClusterSet(k1, "v1", 1, 0, 1)
	once := false
	c.nodes["a"].AddPeer("b", interceptor{c.nodes["b"], func() {
		if !once {
			once = true
			_ = c.nodes["a"].ClusterSet(k2, "v2", 1, 0, 1)
		}
	}})
	c.nodes["a"].FlushReplication()
	if st := c.nodes["a"].ReplStats(); st.Outbox != 1 {
		t.Fatalf("outbox %d, want the write queued during the flush", st.Outbox)
	}
	c.nodes["a"].FlushReplication()
	if r, _ := c.nodes["b"].Get(k2, 0); r.Value != "v2" {
		t.Fatalf("b has %+v", r)
	}
}

// Bug: a node removed during a partition and added back before it heard
// of the removal kept serving the data it had before the partition.
func TestRegression_RejoinedNodeServedItsPrePartitionData(t *testing.T) {
	c := newCluster(t, dcache.Sync)
	cl := c.client(t, nil)
	k := keyOn(c.coord.Map(), "a", "b")
	_ = cl.SetAt(k, "v1", 1, 0)
	a := c.nodes["a"]
	a.SetDown(true) // unreachable for the removal
	c.clk.Advance(2 * time.Second)
	c.coord.Tick(func(n string) dcache.MemberState {
		if n == "a" {
			return dcache.Dead
		}
		return dcache.Alive
	})
	a.SetDown(false)
	if _, err := c.coord.Join("a", a, dcache.JoinOptions{}); err != nil {
		t.Fatal(err)
	}
	if a.Store().Stats().Keys != 0 {
		t.Fatal("rejoined node kept its old data")
	}
}

// Bug: a hand-off copied an entry that had already expired, bringing it
// back to life on the joining node.
func TestRegression_HandOffResurrectedAnExpiredEntry(t *testing.T) {
	clk := dcache.NewFakeClock(scenarios.Start)
	s := dcache.NewStore(10, clk)
	if err := s.Apply("k", dcache.Entry{Value: "v", Version: 1, ExpiresAt: scenarios.Start}); err != nil {
		t.Fatal(err)
	}
	if _, ok := s.Get("k"); ok {
		t.Fatal("expired entry stored")
	}
}

// Bug: a lease as long as the failure detector's dead timeout let the old
// primary keep writing after its replica had been promoted.
func TestRegression_LeaseMustEndBeforeTheNodeIsDeclaredDead(t *testing.T) {
	c := newCluster(t, dcache.Async)
	k := keyOn(c.coord.Map(), "a", "b")
	// Defaults: the lease is 1.5 s, DeadAfter 2 s. At the moment the
	// detector can first declare a dead, a must already refuse writes.
	c.clk.Advance(2 * time.Second)
	if err := c.nodes["a"].ClusterSet(k, "v", 1, 0, 1); !errors.Is(err, dcache.ErrLeaseExpired) {
		t.Fatalf("old primary still writable at the dead timeout: %v", err)
	}
}

// The load-test simulation must keep telling the story the README tells.
func TestRegression_LoadTestSimulationShowsTheTradeOffs(t *testing.T) {
	rs := sim.RunAll()
	rf1, async, syncr, warm := rs[0], rs[1], rs[2], rs[3]
	switch {
	case rf1.Errors == 0 || async.Errors != 0 || syncr.Errors != 0:
		t.Fatalf("errors: RF1 %d, RF2 async %d, RF2 sync %d", rf1.Errors, async.Errors, syncr.Errors)
	case async.StaleReads == 0 || syncr.StaleReads != 0:
		t.Fatalf("stale reads: async %d, sync %d", async.StaleReads, syncr.StaleReads)
	case syncr.InvalidateP50Ms <= async.InvalidateP50Ms:
		t.Fatalf("sync invalidation p50 %v not above async %v", syncr.InvalidateP50Ms, async.InvalidateP50Ms)
	case warm.Phases[2].DBPeakQPS >= async.Phases[2].DBPeakQPS || warm.HandedOff == 0:
		t.Fatalf("join peak: warm %d, cold %d", warm.Phases[2].DBPeakQPS, async.Phases[2].DBPeakQPS)
	}
}
