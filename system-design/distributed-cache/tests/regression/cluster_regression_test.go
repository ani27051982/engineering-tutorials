//go:build regression

// Named bug regressions for the cluster under trouble: nodes that miss
// calls for a moment, queues that grow while a request is on its way,
// leases that are still running when a node is replaced, full stores, and
// requests that no ordinary client sends.
//
// Author: Animesh Kumar Dubey
package regression

import (
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	dcache "tutorials/system-design/distributed-cache"
	"tutorials/system-design/distributed-cache/internal/scenarios"
)

// only returns the verdicts of a detector that sees exactly name dead.
func only(name string) func(string) dcache.MemberState {
	return func(n string) dcache.MemberState {
		if n == name {
			return dcache.Dead
		}
		return dcache.Alive
	}
}

// crash takes a node down and has the coordinator remove it 2 s later.
func (c *cluster) crash(name string) {
	c.nodes[name].SetDown(true)
	c.clk.Advance(2 * time.Second)
	c.coord.Tick(only(name))
}

// join adds a node named d that every other node can reach in process.
func (c *cluster) join(t *testing.T, cl *dcache.ClusterClient, opt dcache.JoinOptions) *dcache.Node {
	t.Helper()
	d := dcache.NewNode("d", 1000, c.clk)
	peers := map[string]dcache.Replicator{}
	for n, node := range c.nodes {
		peers[n] = node
		node.AddPeer("d", d)
	}
	d.ConfigureCluster(dcache.ClusterNodeConfig{Peers: peers})
	if _, err := c.coord.Join("d", d, opt); err != nil {
		t.Fatal(err)
	}
	c.nodes["d"] = d
	cl.AddNode("d", d)
	_ = cl.Refresh()
	return d
}

func read(t *testing.T, cl *dcache.ClusterClient, key string) string {
	t.Helper()
	v, ok, err := cl.Get(key)
	if err != nil {
		t.Fatalf("get %s: %v", key, err)
	}
	if !ok {
		return "(miss)"
	}
	return v
}

// httpNodes starts a cluster of three nodes behind real HTTP servers.
type httpNodes struct {
	clk   *dcache.FakeClock
	nodes map[string]*dcache.Node
	srv   map[string]*httptest.Server
	addrs map[string]string
	coord *dcache.Coordinator
}

func newHTTPNodes(t *testing.T, mode dcache.ReplicationMode, store func(clk dcache.Clock) *dcache.Store) *httpNodes {
	t.Helper()
	h := &httpNodes{clk: dcache.NewFakeClock(scenarios.Start), nodes: map[string]*dcache.Node{},
		srv: map[string]*httptest.Server{}, addrs: map[string]string{}}
	members := map[string]dcache.Member{}
	for _, name := range []string{"a", "b", "c"} {
		n := dcache.NewNodeWithStore(name, store(h.clk))
		n.ConfigureCluster(dcache.ClusterNodeConfig{})
		srv := httptest.NewServer(n)
		t.Cleanup(srv.Close)
		h.nodes[name], h.srv[name], h.addrs[name] = n, srv, srv.URL
		members[name] = dcache.NewHTTPNode(srv.URL, nil)
	}
	h.coord = dcache.NewCoordinator(dcache.CoordinatorConfig{Replication: 2, Mode: mode, Clock: h.clk, Addrs: h.addrs}, members)
	if missed := h.coord.Publish(); len(missed) > 0 {
		t.Fatalf("missed %v", missed)
	}
	return h
}

func (h *httpNodes) client(t *testing.T, mapFrom string) *dcache.ClusterClient {
	t.Helper()
	cl, err := dcache.NewClusterClient(dcache.ClusterClientConfig{
		MapSource: dcache.NewHTTPNode(h.addrs[mapFrom], nil).FetchMap, Clock: h.clk})
	if err != nil {
		t.Fatal(err)
	}
	return cl
}

func plainStore(clk dcache.Clock) *dcache.Store { return dcache.NewStore(1000, clk) }

// smallStore holds 1 MiB in 64 KiB pages: items over 64 KiB are refused.
func smallStore(clk dcache.Clock) *dcache.Store {
	return dcache.NewMemoryStore(dcache.MemoryConfig{MaxBytes: 1 << 20, PageBytes: 64 << 10}, clk)
}

func serve(n http.Handler, method, path, body string) *httptest.ResponseRecorder {
	rec := httptest.NewRecorder()
	n.ServeHTTP(rec, httptest.NewRequest(method, path, strings.NewReader(body)))
	return rec
}

// Bug: replication sent keys and values as JSON strings, which replaces
// every byte that is not valid UTF-8, so a compressed value was right on
// the primary and damaged on its replica.
func TestRegression_ReplicaGotDamagedBinaryValues(t *testing.T) {
	h := newHTTPNodes(t, dcache.Sync, plainStore)
	cl := h.client(t, "c")
	k, v := "", "\x1f\x8b\xff\x00\xfe"
	for i := 0; k == ""; i++ {
		if key := fmt.Sprintf("key-\xff-%d", i); h.coord.Map().Owners(key)[0] == "a" {
			k = key
		}
	}
	if err := cl.SetAt(k, v, 1, time.Minute); err != nil {
		t.Fatal(err)
	}
	h.nodes["a"].SetDown(true)
	if got := read(t, cl, k); got != v {
		t.Fatalf("wrote %x, the replica serves %x", v, got)
	}
}

// afterwards runs hook when a batch was delivered, before the sender hears
// of it.
type afterwards struct {
	dcache.Replicator
	hook func()
}

func (a afterwards) Replicate(epoch uint64, ops []dcache.ReplOp) error {
	err := a.Replicator.Replicate(epoch, ops)
	a.hook()
	return err
}

// Bug: a flush cut its queue by the length it had sent. If the node was
// removed meanwhile (which empties the queue), or a second flush had sent
// the same entries, the cut panicked with the cluster lock held.
func TestRegression_FlushPanickedWhenItsQueueChanged(t *testing.T) {
	for _, during := range []string{"removed", "second flush"} {
		c := newCluster(t, dcache.Async)
		a, first := c.nodes["a"], true
		_ = a.ClusterSet(keyOn(c.coord.Map(), "a", "b"), "v", 1, 0, 1)
		a.AddPeer("b", afterwards{c.nodes["b"], func() {
			if !first {
				return
			}
			first = false
			if during == "removed" {
				_ = a.ApplyMap(dcache.ClusterMap{Epoch: 2, Members: []string{"b", "c"}, Replication: 2}, 0)
			} else {
				a.FlushReplication()
			}
		}})
		a.FlushReplication()
		if st := a.ReplStats(); st.Outbox != 0 || st.OutboxBytes != 0 {
			t.Fatalf("%s: stats %+v", during, st)
		}
	}
}

// Bug: when the outbox was full and new writes pushed out old ones during
// a flush, the flush then removed the new writes, which were never sent.
func TestRegression_FullOutboxLostTheWritesQueuedDuringAFlush(t *testing.T) {
	c := newCluster(t, dcache.Async)
	a, ks := c.nodes["a"], keysOn(c.coord.Map(), "a", "b", 5)
	version := uint64(0)
	write := func(k string) {
		version++
		if err := a.ClusterSet(k, "v", version, 0, 1); err != nil {
			t.Fatal(err)
		}
	}
	for i := 0; i < dcache.OutboxLimit; i++ {
		write(ks[0])
	}
	once := false
	a.AddPeer("b", interceptor{c.nodes["b"], func() {
		if !once {
			once = true
			for _, k := range ks {
				write(k)
			}
		}
	}})
	a.FlushReplication()
	a.FlushReplication()
	for _, k := range ks {
		if r, _ := c.nodes["b"].Get(k, 0); r.Status != dcache.Hit {
			t.Fatalf("%s never reached the replica", k)
		}
	}
	if st := a.ReplStats(); st.Outbox != 0 {
		t.Fatalf("stats %+v", st)
	}
}

// batchSizes records the bytes of values in every batch.
type batchSizes struct {
	dcache.Replicator
	seen *[]int
}

func (b batchSizes) Replicate(epoch uint64, ops []dcache.ReplOp) error {
	n := 0
	for _, op := range ops {
		n += len(op.Entry.Value)
	}
	*b.seen = append(*b.seen, n)
	return b.Replicator.Replicate(epoch, ops)
}

// Bug: a flush and a hand-off sent everything in one request. Over the
// receiver's body limit it was refused, and refused again on every retry.
func TestRegression_LongQueueWentOutAsOneRequest(t *testing.T) {
	c := newCluster(t, dcache.Async)
	a, m := c.nodes["a"], c.coord.Map()
	for _, k := range keysOn(m, "a", "b", 40) {
		if err := a.ClusterSet(k, strings.Repeat("x", 100<<10), 1, 0, 1); err != nil {
			t.Fatal(err)
		}
	}
	var sizes []int
	a.AddPeer("b", batchSizes{c.nodes["b"], &sizes})
	if n := a.FlushReplication(); n != 40 {
		t.Fatalf("shipped %d", n)
	}
	d := dcache.NewNode("d", 1000, c.clk)
	a.AddPeer("d", batchSizes{d, &sizes})
	next := m
	next.Epoch, next.Members = 2, []string{"d"}
	if n, err := a.HandOff("d", next, 0); n != 40 || err != nil || d.Store().Stats().Keys != 40 {
		t.Fatalf("handed off %d (%v), d holds %d", n, err, d.Store().Stats().Keys)
	}
	for _, s := range sizes {
		if s > 1<<20 {
			t.Fatalf("one request carried %d bytes (all: %v)", s, sizes)
		}
	}
}

// Bug: a delete succeeded when one owner took it, and nobody remembered the
// owner that had not answered. After a pause too short to be declared
// dead, the primary served the old value until its TTL.
func TestRegression_PrimaryServedTheOldValueAfterAShortPause(t *testing.T) {
	for _, mode := range []dcache.ReplicationMode{dcache.Async, dcache.Sync} {
		c := newCluster(t, mode)
		cl := c.client(t, nil)
		k := keyOn(c.coord.Map(), "a", "b")
		_ = cl.SetAt(k, "v1", 1, time.Hour)
		c.nodes["a"].FlushReplication()
		c.nodes["a"].SetDown(true)
		if err := cl.DeleteAt(k, 2); err != nil {
			t.Fatal(err)
		}
		remembered := cl.Stats().MissedInvalidations
		c.clk.Advance(time.Second)
		c.nodes["a"].SetDown(false)
		c.coord.Publish()
		c.clk.Advance(10 * time.Minute) // longer than a tombstone lives
		if got := read(t, cl, k); got != "(miss)" {
			t.Fatalf("%v: read %s after its delete was acknowledged", mode, got)
		}
		if left := cl.Stats().MissedInvalidations; remembered != 1 || left != 0 {
			t.Fatalf("%v: %d deletes remembered, %d still to deliver", mode, remembered, left)
		}
	}
}

// Bug: the same with a write. While the primary was away its new value went
// to the replica, and when it came back the writer read the old one.
func TestRegression_PrimaryHidAWriteThatWentToItsReplica(t *testing.T) {
	for _, mode := range []dcache.ReplicationMode{dcache.Async, dcache.Sync} {
		c := newCluster(t, mode)
		cl := c.client(t, nil)
		k := keyOn(c.coord.Map(), "a", "b")
		_ = cl.SetAt(k, "v1", 1, time.Hour)
		c.nodes["a"].SetDown(true)
		if err := cl.SetAt(k, "v2", 2, time.Hour); err != nil {
			t.Fatal(err)
		}
		if got := read(t, cl, k); got != "v2" {
			t.Fatalf("%v: from the replica: %s", mode, got)
		}
		c.nodes["a"].SetDown(false)
		c.coord.Publish()
		if got := read(t, cl, k); got == "v1" {
			t.Fatalf("%v: read v1 after v2 was acknowledged", mode)
		}
		// The row can be cached again at the same version.
		if err := cl.SetAt(k, "v2", 2, time.Hour); err != nil || read(t, cl, k) != "v2" {
			t.Fatalf("%v: refill: %v", mode, err)
		}
	}
}

// The same on the replica's side: it misses the delete, the primary has it
// but crashes, and the replica is promoted. The client that deleted must
// not read the old value; and with a flush before the crash, nobody does.
func TestRegression_ReplicaThatMissedADeleteWasPromotedWithTheOldValue(t *testing.T) {
	for _, flushed := range []bool{false, true} {
		c := newCluster(t, dcache.Sync)
		cl := c.client(t, nil)
		reader := cl
		k := keyOn(c.coord.Map(), "a", "b")
		_ = cl.SetAt(k, "v1", 1, time.Hour)
		c.nodes["b"].SetDown(true)
		if err := cl.DeleteAt(k, 2); err != nil {
			t.Fatal(err)
		}
		c.nodes["b"].SetDown(false)
		if flushed {
			c.nodes["a"].FlushReplication()
			reader = c.client(t, nil) // another process: it knows of no delete
		}
		c.crash("a")
		_ = reader.Refresh()
		if got := read(t, reader, k); got != "(miss)" {
			t.Fatalf("flushed %v: the promoted replica serves %s", flushed, got)
		}
	}
}

// keyThatMovesFromBToD returns a key of a, with b as its replica until d
// joins and takes b's place.
func keyThatMovesFromBToD(c *cluster) string {
	old, next := c.coord.Map(), c.coord.Map()
	next.Members = []string{"a", "b", "c", "d"}
	for i := 0; ; i++ {
		k := fmt.Sprintf("key-%d", i)
		if o, n := old.Owners(k), next.Owners(k); o[0] == "a" && o[1] == "b" && n[0] == "a" && n[1] == "d" {
			return k
		}
	}
}

// Bug: a node that a join relieved of a key kept its copy. It got no more
// writes for it, and served the old value when two later failures made it
// an owner again.
func TestRegression_FormerOwnerServedItsOldCopyWhenItGotTheKeyBack(t *testing.T) {
	c := newCluster(t, dcache.Sync)
	cl := c.client(t, nil)
	k := keyThatMovesFromBToD(c)
	_ = cl.SetAt(k, "v1", 1, time.Hour)
	c.join(t, cl, dcache.JoinOptions{Warm: true})
	if _, ok := c.nodes["b"].Store().Get(k); ok {
		t.Fatal("b kept a key it no longer owns")
	}
	if err := cl.SetAt(k, "v2", 2, time.Hour); err != nil {
		t.Fatal(err)
	}
	c.crash("d")
	_ = cl.Refresh()
	if got := read(t, cl, k); got != "v2" {
		t.Fatalf("after d left: %s", got)
	}
	c.crash("a")
	_ = cl.Refresh()
	if got := read(t, cl, k); got == "v1" {
		t.Fatalf("owners %v serve v1 although v2 was acknowledged", cl.Owners(k))
	}
}

// Bug: a write queued before a join went out after it, to a node that no
// longer owned the key and had just dropped it. The copy grew old there in
// the same way.
func TestRegression_QueuedWriteReachedANodeThatNoLongerOwnsTheKey(t *testing.T) {
	c := newCluster(t, dcache.Async)
	cl := c.client(t, nil)
	k := keyThatMovesFromBToD(c)
	_ = cl.SetAt(k, "v1", 1, time.Hour)
	c.join(t, cl, dcache.JoinOptions{})
	c.nodes["a"].FlushReplication()
	if _, ok := c.nodes["b"].Store().Get(k); ok {
		t.Fatalf("b took a key of %v", cl.Owners(k))
	}
	if st := c.nodes["a"].ReplStats(); st.Outbox != 0 {
		t.Fatalf("stats %+v", st)
	}
}

// cut stands for a member the coordinator cannot reach.
type cut struct{}

func (cut) ApplyMap(dcache.ClusterMap, time.Duration) error     { return dcache.ErrNodeDown }
func (cut) HandOff(string, dcache.ClusterMap, int) (int, error) { return 0, dcache.ErrNodeDown }

// switchable is a member that can be cut off from the coordinator only.
type switchable struct {
	dcache.Member
	cut *bool
}

func (s switchable) ApplyMap(m dcache.ClusterMap, lease time.Duration) error {
	if *s.cut {
		return cut{}.ApplyMap(m, lease)
	}
	return s.Member.ApplyMap(m, lease)
}

// cutCluster is newCluster with a member a that can be cut off.
func cutCluster(t *testing.T, mode dcache.ReplicationMode) (*cluster, *bool) {
	t.Helper()
	c, off := newCluster(t, mode), false
	members := map[string]dcache.Member{"a": switchable{c.nodes["a"], &off}, "b": c.nodes["b"], "c": c.nodes["c"]}
	c.coord = dcache.NewCoordinator(dcache.CoordinatorConfig{Replication: 2, Mode: mode, Clock: c.clk}, members)
	c.coord.Publish()
	return c, &off
}

// Bug: the dead timeout runs from the last heartbeat the peers heard, the
// lease from the coordinator's last call. When the coordinator had still
// reached a node shortly before the verdict, its replica was promoted
// while its lease ran, and two nodes accepted writes for one key.
func TestRegression_ReplicaWasPromotedWhileTheOldLeaseStillRan(t *testing.T) {
	c, off := cutCluster(t, dcache.Async)
	k := keyOn(c.coord.Map(), "a", "b")
	c.clk.Advance(1800 * time.Millisecond) // a's peers hear nothing from it
	c.coord.Publish()                      // but the coordinator still does
	*off = true
	promoted := time.Duration(0)
	for at := 2000 * time.Millisecond; at <= 4*time.Second; at += 200 * time.Millisecond {
		c.clk.Advance(200 * time.Millisecond)
		c.coord.Tick(only("a"))
		epoch := c.coord.Map().Epoch
		oldErr := c.nodes["a"].ClusterSet(k, "via a", uint64(at), 0, 1)
		newErr := c.nodes["b"].ClusterSet(k, "via b", uint64(at), 0, epoch)
		if oldErr == nil && newErr == nil {
			t.Fatalf("at %v both a and b accepted a write", at)
		}
		if newErr == nil && promoted == 0 {
			promoted = at
		}
	}
	if want := 3400 * time.Millisecond; promoted != want { // 1.8 s + the 1.5 s lease, next round
		t.Fatalf("b was promoted at %v, want %v", promoted, want)
	}
}

// Bug: the same with a join. A member that missed the new map went on as
// primary of keys that the new node accepted writes for.
func TestRegression_JoinedNodeAcceptedWritesBesideTheOldPrimary(t *testing.T) {
	c, off := cutCluster(t, dcache.Async)
	old := c.coord.Map()
	*off = true
	d := c.join(t, c.client(t, nil), dcache.JoinOptions{})
	k := ""
	for i := 0; k == ""; i++ {
		if key := fmt.Sprintf("key-%d", i); old.Owners(key)[0] == "a" && c.coord.Map().Owners(key)[0] == "d" {
			k = key
		}
	}
	if err := c.nodes["a"].ClusterSet(k, "via a", 1, 0, 1); err != nil {
		t.Fatalf("a's lease still runs: %v", err)
	}
	if err := d.ClusterSet(k, "via d", 2, 0, 2); !errors.Is(err, dcache.ErrLeaseExpired) {
		t.Fatalf("d accepted a write beside a: %v", err)
	}
	c.clk.Advance(1500 * time.Millisecond)
	c.coord.Publish()
	if err := c.nodes["a"].ClusterSet(k, "via a", 3, 0, 1); !errors.Is(err, dcache.ErrLeaseExpired) {
		t.Fatalf("a: %v", err)
	}
	if err := d.ClusterSet(k, "via d", 4, 0, 2); err != nil {
		t.Fatalf("d has no lease after a's ended: %v", err)
	}
}

// hanging is a member that answers only when release is closed.
type hanging struct {
	dcache.Member
	release chan struct{}
}

func (h hanging) ApplyMap(dcache.ClusterMap, time.Duration) error {
	<-h.release
	return dcache.ErrNodeDown
}

// Bug: the coordinator called its members one after the other, so one that
// hung kept the leases of those behind it from being renewed.
func TestRegression_HangingMemberHeldBackTheOtherLeases(t *testing.T) {
	c := newCluster(t, dcache.Async)
	release := make(chan struct{})
	coord := dcache.NewCoordinator(dcache.CoordinatorConfig{Replication: 2, Mode: dcache.Async, Clock: c.clk},
		map[string]dcache.Member{"a": hanging{c.nodes["a"], release}, "b": c.nodes["b"], "c": c.nodes["c"]})
	c.clk.Advance(1500 * time.Millisecond) // every lease has ended
	done := make(chan struct{})
	go func() { coord.Publish(); close(done) }()
	defer func() { close(release); <-done }()
	k := keyOn(c.coord.Map(), "b", "c")
	deadline := time.Now().Add(20 * time.Second)
	for v := uint64(1); c.nodes["b"].ClusterSet(k, "v", v, 0, 1) != nil; v++ {
		if time.Now().After(deadline) {
			t.Fatal("b's lease is not renewed while a hangs")
		}
		time.Sleep(time.Millisecond)
	}
}

// Bug: a node whose batch was refused for a stale epoch dropped its whole
// queue, also when it had only not heard of the new map yet and was still
// a member. The replicas never got those invalidations.
func TestRegression_QueueWasLostWhenAPeerHeardOfTheNewMapFirst(t *testing.T) {
	c := newCluster(t, dcache.Async)
	a, b := c.nodes["a"], c.nodes["b"]
	k := keyOn(c.coord.Map(), "a", "b")
	_ = a.ClusterSet(k, "v1", 1, time.Hour, 1)
	a.FlushReplication()
	_ = a.ClusterDelete(k, 2, 1)
	next := c.coord.Map()
	next.Epoch = 2
	_ = b.ApplyMap(next, time.Second)
	if n := a.FlushReplication(); n != 0 {
		t.Fatalf("a batch with the old epoch was applied (%d)", n)
	}
	_ = a.ApplyMap(next, time.Second)
	if n := a.FlushReplication(); n != 1 {
		t.Fatalf("shipped %d after the new map", n)
	}
	if r, _ := b.Get(k, 0); r.Status != dcache.Miss {
		t.Fatalf("b still serves %+v", r)
	}
}

// Bug: the queue of a removed node stayed for ever, and every flush called
// the dead node again.
func TestRegression_FlushCalledARemovedNodeForEver(t *testing.T) {
	c := newCluster(t, dcache.Async)
	a, calls := c.nodes["a"], 0
	_ = a.ClusterSet(keyOn(c.coord.Map(), "a", "b"), "v", 1, 0, 1)
	a.AddPeer("b", interceptor{c.nodes["b"], func() { calls++ }})
	c.crash("b")
	a.FlushReplication()
	if st := a.ReplStats(); st.Outbox != 0 || calls != 0 {
		t.Fatalf("outbox %d, %d calls", st.Outbox, calls)
	}
}

// Bug: a synchronous write was acknowledged although the replica had no
// memory for the item, or counted it as expired and kept its older copy.
func TestRegression_SyncWriteWasAcknowledgedWithoutAReplica(t *testing.T) {
	h := newHTTPNodes(t, dcache.Sync, smallStore)
	k := keyOn(h.coord.Map(), "a", "b")
	for i := 0; i < 20_000; i++ { // all of b's pages go to the smallest class
		_ = h.nodes["b"].Store().Put(fmt.Sprintf("s%d", i), "v", 1, 0)
	}
	if err := h.client(t, "c").SetAt(k, strings.Repeat("x", 1000), 1, 0); !errors.Is(err, dcache.ErrReplicaUnavailable) {
		t.Fatalf("err %v, on the replica: %v", err, h.nodes["b"].Store().Stats().Keys)
	}
	if st := h.nodes["a"].ReplStats(); st.Outbox != 0 {
		t.Fatalf("a refused item waits for a retry that would be refused too: %+v", st)
	}
}

func TestRegression_ReplicaWithAFastClockIgnoredTheDelete(t *testing.T) {
	ca, cb := dcache.NewFakeClock(scenarios.Start), dcache.NewFakeClock(scenarios.Start.Add(61*time.Second))
	a, b := dcache.NewNode("a", 10, ca), dcache.NewNode("b", 10, cb)
	a.ConfigureCluster(dcache.ClusterNodeConfig{Peers: map[string]dcache.Replicator{"b": b}})
	b.ConfigureCluster(dcache.ClusterNodeConfig{Peers: map[string]dcache.Replicator{"a": a}})
	m := dcache.ClusterMap{Epoch: 1, Members: []string{"a", "b"}, Replication: 2, Mode: dcache.Sync}
	_, _ = a.ApplyMap(m, time.Minute), b.ApplyMap(m, time.Minute)
	k := keyOn(m, "a", "b")
	if err := a.ClusterSet(k, "v1", 1, time.Hour, 1); err != nil {
		t.Fatal(err)
	}
	if err := a.ClusterDelete(k, 2, 1); err != nil {
		t.Fatal(err)
	}
	if r, _ := b.Get(k, 0); r.Status != dcache.Miss {
		t.Fatalf("the replica still serves %+v", r)
	}
}

// Bug: in a full store the small tombstone found no page in its size
// class. The delete was answered with "stale version" and left no trace,
// so a late older write was served.
func TestRegression_FullStoreCouldNotRememberADelete(t *testing.T) {
	for _, key := range []string{"k", strings.Repeat("k", 3000)} { // a tombstone below and above the other items
		n := dcache.NewNodeWithStore("a", dcache.NewMemoryStore(dcache.MemoryConfig{MaxBytes: 256 << 10, PageBytes: 16 << 10}, nil))
		_ = n.Store().Put(key, strings.Repeat("v", 1000), 1, 0)
		for i := 0; i < 1000; i++ {
			_ = n.Store().Put(fmt.Sprintf("fill%d", i), strings.Repeat("v", 1000), 1, 0)
		}
		if n.Store().Stats().Evictions == 0 {
			t.Fatal("the store is not full")
		}
		if rec := serve(n, "DELETE", "/cache/"+key+"?version=2", ""); rec.Code != 204 {
			t.Fatalf("delete: %d %s", rec.Code, rec.Body)
		}
		if rec := serve(n, "PUT", "/cache/"+key+"?version=1", strings.Repeat("v", 1000)); rec.Code != 409 {
			t.Fatalf("late older write: %d %s", rec.Code, rec.Body)
		}
		if st := n.Store().Stats(); st.ChunkBytes > st.MaxBytes {
			t.Fatalf("stats %+v", st)
		}
	}
}

// Bug: a refused update removed the tombstone too, so a slow reader's old
// row was accepted after it.
func TestRegression_RefusedFillForgotTheInvalidation(t *testing.T) {
	s := smallStore(dcache.NewFakeClock(scenarios.Start))
	_ = s.Put("k", "v1", 1, 0)
	_ = s.Delete("k", 2, time.Minute)
	if err := s.Put("k", strings.Repeat("x", 70<<10), 2, 0); !errors.Is(err, dcache.ErrTooLarge) {
		t.Fatalf("err %v", err)
	}
	if err := s.Put("k", "v1", 1, 0); !errors.Is(err, dcache.ErrStaleVersion) {
		t.Fatalf("the row before the refused one was accepted: %v", err)
	}
}

// Bug: when the primary refused an update it dropped only its own copy.
func TestRegression_RefusedUpdateStayedOnTheReplica(t *testing.T) {
	for _, mode := range []dcache.ReplicationMode{dcache.Async, dcache.Sync} {
		h := newHTTPNodes(t, mode, smallStore)
		cl, k := h.client(t, "c"), keyOn(h.coord.Map(), "a", "b")
		_ = cl.SetAt(k, "v1", 1, 0)
		h.nodes["a"].FlushReplication()
		if err := cl.SetAt(k, strings.Repeat("x", 70<<10), 2, 0); !errors.Is(err, dcache.ErrTooLarge) {
			t.Fatalf("err %v", err)
		}
		h.nodes["a"].FlushReplication()
		h.nodes["a"].SetDown(true)
		if got := read(t, cl, k); got != "(miss)" {
			t.Fatalf("%v: the replica still serves %s", mode, got)
		}
	}
}

// Bug: a body over 1 MiB was refused before the store saw it, so the old
// value stayed and the refusal was not counted.
func TestRegression_OversizedBodyLeftTheOldValueServed(t *testing.T) {
	for _, size := range []int{dcache.MaxValueBytes + 1, 3 * dcache.MaxValueBytes} {
		n := dcache.NewNode("a", 10, nil)
		serve(n, "PUT", "/cache/k?version=1", "old")
		if rec := serve(n, "PUT", "/cache/k?version=2", strings.Repeat("x", size)); rec.Code != 413 {
			t.Fatalf("status %d", rec.Code)
		}
		if rec := serve(n, "GET", "/cache/k", ""); rec.Code != 404 || n.Store().Stats().Rejected != 1 {
			t.Fatalf("GET %d %s, stats %+v", rec.Code, rec.Body, n.Store().Stats())
		}
		// An older one changes nothing.
		serve(n, "PUT", "/cache/k?version=5", "newer")
		if rec := serve(n, "PUT", "/cache/k?version=4", strings.Repeat("x", size)); rec.Code != 409 {
			t.Fatalf("stale oversized write: %d", rec.Code)
		}
	}
}

// Bug: peers and clients remembered a member's address by its name, so one
// that came back on another address was never reached again.
func TestRegression_RejoinedNodeAtANewAddressWasNeverReached(t *testing.T) {
	h := newHTTPNodes(t, dcache.Sync, plainStore)
	cl := h.client(t, "c")
	asPrimary, asReplica := keyOn(h.coord.Map(), "b", "a"), keyOn(h.coord.Map(), "a", "b")
	_, _ = cl.SetAt(asPrimary, "v1", 1, 0), cl.SetAt(asReplica, "v1", 1, 0)
	h.srv["b"].Close()
	h.clk.Advance(2 * time.Second)
	h.coord.Tick(only("b"))
	b := dcache.NewNode("b", 1000, h.clk)
	b.ConfigureCluster(dcache.ClusterNodeConfig{})
	srv := httptest.NewServer(b)
	defer srv.Close()
	if _, err := h.coord.Join("b", dcache.NewHTTPNode(srv.URL, nil), dcache.JoinOptions{Addr: srv.URL}); err != nil {
		t.Fatal(err)
	}
	h.clk.Advance(time.Second)
	h.coord.Publish()
	for _, k := range []string{asPrimary, asReplica} {
		if err := cl.SetAt(k, "v2", 2, 0); err != nil {
			t.Fatalf("%s: %v", k, err)
		}
		if _, ok := b.Store().Get(k); !ok {
			t.Fatalf("%s is not on the new b", k)
		}
	}
}

// Bug: on a node in cluster mode a write without an epoch, or with one that
// could not be read, skipped the primary check, the lease and the
// replication, and was answered with 204.
func TestRegression_WriteWithoutAnEpochSkippedTheFencing(t *testing.T) {
	c := newCluster(t, dcache.Sync)
	k := keyOn(c.coord.Map(), "a", "b")
	for _, epoch := range []string{"", "&epoch=", "&epoch=abc", "&epoch=-1", "&epoch=99999999999999999999"} {
		for name, n := range c.nodes {
			for _, method := range []string{"PUT", "DELETE"} {
				if rec := serve(n, method, "/cache/"+k+"?version=1"+epoch, "x"); rec.Code != 400 {
					t.Fatalf("%s on %s with %q: %d", method, name, epoch, rec.Code)
				}
			}
		}
	}
	if _, err := c.nodes["a"].Set(k, "v", 1, 0); !errors.Is(err, dcache.ErrEpochRequired) {
		t.Fatalf("in process: %v", err)
	}
}

// Bug: GET /metrics wrote to the network with the metrics' locks held, so a
// scraper that stopped reading stopped every request on the node.
func TestRegression_SlowScraperBlockedEveryRequest(t *testing.T) {
	n := dcache.NewNode("a", 10, nil)
	serve(n, "GET", "/cache/k", "")
	w := &stuckWriter{entered: make(chan struct{}), release: make(chan struct{})}
	scraped := make(chan struct{})
	go func() { n.Metrics().Registry.WritePrometheus(w); close(scraped) }()
	defer func() { close(w.release); <-scraped }()
	<-w.entered
	answered := make(chan struct{})
	go func() { serve(n, "GET", "/cache/k", ""); close(answered) }()
	select {
	case <-answered:
	case <-time.After(20 * time.Second):
		t.Fatal("no request is answered while a scraper does not read")
	}
}

// stuckWriter blocks in the first Write that carries a counter's value,
// that is in the middle of the text.
type stuckWriter struct {
	entered, release chan struct{}
	once             sync.Once
}

func (s *stuckWriter) Write(p []byte) (int, error) {
	if strings.Contains(string(p), "dcache_http_requests_total{") {
		s.once.Do(func() { close(s.entered); <-s.release })
	}
	return len(p), nil
}

// Bug: every unknown path under /cluster/ and every invented method became
// a metric series of its own, which is never freed.
func TestRegression_UnknownPathsAddedMetricSeries(t *testing.T) {
	n := dcache.NewNode("a", 10, nil)
	for i := 0; i < 300; i++ {
		serve(n, "GET", fmt.Sprintf("/cluster/x%d", i), "")
		serve(n, fmt.Sprintf("M%d", i), "/z", "")
	}
	if got := strings.Count(n.Metrics().Registry.String(), "dcache_http_requests_total{"); got != 2 {
		t.Fatalf("%d series", got)
	}
}

// Bug: ttl_ms was multiplied without a check, so a huge value became
// "never" or a few microseconds, and a negative TTL in process "never".
func TestRegression_HugeAndNegativeTTLsMeantSomethingElse(t *testing.T) {
	n := dcache.NewNode("a", 10, dcache.NewFakeClock(scenarios.Start))
	for _, ms := range []string{"9223372036855", "18446744073710", "9223372036854775807", "9223372036854775808"} {
		if rec := serve(n, "PUT", "/cache/k?version=1&ttl_ms="+ms, "x"); rec.Code != 400 {
			t.Fatalf("ttl_ms=%s: %d", ms, rec.Code)
		}
		if rec := serve(n, "PUT", "/cluster/map?lease_ms="+ms, `{"epoch":1,"members":["a"]}`); rec.Code != 400 {
			t.Fatalf("lease_ms=%s: %d", ms, rec.Code)
		}
	}
	if _, err := n.Set("k", "x", 1, -time.Second); !errors.Is(err, dcache.ErrBadTTL) {
		t.Fatalf("in process: %v", err)
	}
	h := dcache.NewHTTPNode("http://127.0.0.1:1", nil)
	if _, err := h.Set("k", "x", 1, -time.Second); !errors.Is(err, dcache.ErrBadTTL) {
		t.Fatalf("over HTTP: %v", err)
	}
	srv := httptest.NewServer(n)
	defer srv.Close()
	if ok, err := dcache.NewHTTPNode(srv.URL, nil).Set("k", "x", 1, 1<<63-1); !ok || err != nil {
		t.Fatalf("the longest TTL: %v %v", ok, err)
	}
}

// slowGet runs hook after a node has answered a Get, before the client
// hears of it.
type slowGet struct {
	dcache.NodeAPI
	hook func()
}

func (s *slowGet) Get(key string, ifVersion uint64) (dcache.GetResult, error) {
	r, err := s.NodeAPI.Get(key, ifVersion)
	if h := s.hook; h != nil {
		s.hook = nil
		h()
	}
	return r, err
}

// Bug: a read on its way during the client's own write put the old value
// into the near cache after the write, which then hid the new one.
func TestRegression_NearCacheKeptAReadOlderThanTheClientsOwnWrite(t *testing.T) {
	clk := dcache.NewFakeClock(scenarios.Start)
	slow := &slowGet{NodeAPI: dcache.NewNode("a", 10, clk)}
	cl, err := dcache.NewClient(dcache.Config{Nodes: map[string]dcache.NodeAPI{"a": slow}, Versions: dcache.NewCounter(0), Clock: clk,
		Near: &dcache.NearConfig{Capacity: 5, HotAfter: 1, RevalidateAfter: time.Minute}})
	if err != nil {
		t.Fatal(err)
	}
	_ = cl.Set("k", "v1", 0)
	slow.hook = func() { _ = cl.Set("k", "v2", 0) }
	_, _, _ = cl.Get("k")
	if v, _, _ := cl.Get("k"); v != "v2" {
		t.Fatalf("after its own write of v2 the client reads %s", v)
	}
}

// Bug: Update returned the cache's error as if the update had failed,
// although the row was saved.
func TestRegression_UpdateDuringACacheOutageLookedLikeAFailedUpdate(t *testing.T) {
	c := newCluster(t, dcache.Sync)
	db := dcache.NewSlowDB(map[string]string{"k": "v1"}, 0, nil)
	aside := dcache.NewCacheAside(c.client(t, nil), db, time.Hour)
	_, _ = aside.Get("k")
	for _, n := range c.nodes {
		n.SetDown(true)
	}
	err := aside.Update("k", "v2")
	if !errors.Is(err, dcache.ErrNotInvalidated) || !errors.Is(err, dcache.ErrNodeDown) {
		t.Fatalf("err %v", err)
	}
	for _, n := range c.nodes {
		n.SetDown(false)
	}
	c.coord.Publish()
	// The cluster client delivers what it could not say during the outage.
	if v, _ := aside.Get("k"); v != "v2" {
		t.Fatalf("after the outage: %s", v)
	}
}

// Bug: an address that is not a URL, in a hand-off's map, ended in a nil
// pointer panic and a closed connection.
func TestRegression_BadAddressInAHandOffPanicked(t *testing.T) {
	n := dcache.NewNode("a", 10, nil)
	_ = n.Store().Set("k", "v", 1, 0)
	if err := n.ApplyMap(dcache.ClusterMap{Epoch: 1, Members: []string{"a"}}, time.Minute); err != nil {
		t.Fatal(err)
	}
	srv := httptest.NewServer(n)
	defer srv.Close()
	resp, err := http.Post(srv.URL+"/cluster/handoff?to=z", "", strings.NewReader(`{"epoch":2,"members":["z"],"addrs":{"z":"http://bad host"}}`))
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	if body, _ := io.ReadAll(resp.Body); resp.StatusCode != 500 {
		t.Fatalf("%d %s", resp.StatusCode, body)
	}
}
