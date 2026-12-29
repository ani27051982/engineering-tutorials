// Unit tests for client.go in the distributed-cache package.
//
// Author: Animesh Kumar Dubey

package dcache

import (
	"errors"
	"strings"
	"testing"
	"time"
)

func TestNewClientValidates(t *testing.T) {
	if _, err := NewClient(Config{}); err == nil {
		t.Fatal("no nodes")
	}
	if _, err := NewClient(Config{Nodes: map[string]NodeAPI{"a": NewNode("a", 1, nil)}}); err == nil {
		t.Fatal("no versions")
	}
	c, err := NewClient(Config{Nodes: map[string]NodeAPI{"a": NewNode("a", 1, nil)}, Versions: NewCounter(0)})
	if err != nil || len(c.Owners("k")) != 1 || c.Near() != nil {
		t.Fatalf("defaults: %v", err)
	}
}

func TestClientWritesBothReplicasAndReadsPrimary(t *testing.T) {
	clk, nodes := cluster(100)
	c := client(t, clk, nodes, nil, NewCounter(0))
	if err := c.Set("k", "v", 0); err != nil {
		t.Fatal(err)
	}
	owners := c.Owners("k")
	for _, n := range owners {
		if _, ok := nodes[n].Store().Get("k"); !ok {
			t.Fatalf("replica %s missing the key", n)
		}
	}
	other := map[string]bool{"a": true, "b": true, "c": true}
	delete(other, owners[0])
	delete(other, owners[1])
	for n := range other {
		if nodes[n].Store().Stats().Keys != 0 {
			t.Fatalf("non-replica %s stored the key", n)
		}
	}
	if v, ok, err := c.Get("k"); v != "v" || !ok || err != nil {
		t.Fatalf("get %q %v %v", v, ok, err)
	}
	if v, ok, err := c.Get("missing"); v != "" || ok || err != nil {
		t.Fatalf("miss %q %v %v", v, ok, err)
	}
}

func TestClientFailsOverWhenPrimaryIsDown(t *testing.T) {
	clk, nodes := cluster(100)
	c := client(t, clk, nodes, nil, NewCounter(0))
	_ = c.Set("k", "v", 0)
	owners := c.Owners("k")
	nodes[owners[0]].SetDown(true)
	if v, ok, err := c.Get("k"); v != "v" || !ok || err != nil {
		t.Fatalf("failover read %q %v %v", v, ok, err)
	}
	nodes[owners[1]].SetDown(true)
	if _, _, err := c.Get("k"); !errors.Is(err, ErrAllReplicasDown) {
		t.Fatalf("both down: %v", err)
	}
	if err := c.Set("k", "w", 0); !errors.Is(err, ErrAllReplicasDown) {
		t.Fatalf("write with both down: %v", err)
	}
	nodes[owners[0]].SetDown(false)
	if err := c.Set("k", "w", 0); err != nil {
		t.Fatalf("partial write must succeed: %v", err)
	}
	st := c.Stats()
	if st.Failovers != 6 || st.Errors != 2 || st.PartialWrites != 1 || st.Writes != 3 {
		t.Fatalf("stats %+v", st)
	}
}

func TestClientDeleteRemovesFromReplicas(t *testing.T) {
	clk, nodes := cluster(100)
	c := client(t, clk, nodes, nil, NewCounter(0))
	_ = c.Set("k", "v", 0)
	if err := c.Delete("k"); err != nil {
		t.Fatal(err)
	}
	if _, ok, _ := c.Get("k"); ok {
		t.Fatal("deleted key still served")
	}
	// A write stamped before the delete cannot bring it back.
	_ = c.SetAt("k", "old", 1, 0)
	if _, ok, _ := c.Get("k"); ok {
		t.Fatal("older write resurrected the key")
	}
}

func TestNearCacheServesHotKeysLocallyAndRevalidates(t *testing.T) {
	clk, nodes := cluster(100)
	versions := NewCounter(0)
	near := &NearConfig{Capacity: 2, HotAfter: 2, RevalidateAfter: time.Second}
	a := client(t, clk, nodes, near, versions)
	b := client(t, clk, nodes, nil, versions)
	_ = b.Set("k", "v1", 0)
	a.Get("k") // 1st read: not hot yet
	if a.Near().Len() != 0 {
		t.Fatal("cold key admitted")
	}
	a.Get("k") // 2nd read: hot, cached locally
	if a.Near().Len() != 1 {
		t.Fatal("hot key not admitted")
	}
	_ = b.Set("k", "v2", 0)
	if v, _, _ := a.Get("k"); v != "v1" {
		t.Fatalf("within RevalidateAfter the local copy is served, got %s", v)
	}
	clk.Advance(time.Second)
	if v, _, _ := a.Get("k"); v != "v2" {
		t.Fatalf("after RevalidateAfter the new version must be fetched, got %s", v)
	}
	clk.Advance(time.Second)
	if v, _, _ := a.Get("k"); v != "v2" {
		t.Fatalf("got %s", v)
	}
	st := a.Stats()
	if st.NearHits != 1 || st.Revalidations != 2 || st.NotModified != 1 || st.Hits != 3 {
		t.Fatalf("stats %+v", st)
	}
}

func TestNearCacheDropsKeysDeletedOnTheCluster(t *testing.T) {
	clk, nodes := cluster(100)
	versions := NewCounter(0)
	a := client(t, clk, nodes, &NearConfig{Capacity: 2, HotAfter: 1, RevalidateAfter: time.Second}, versions)
	b := client(t, clk, nodes, nil, versions)
	_ = b.Set("k", "v", 0)
	a.Get("k")
	_ = b.Delete("k")
	clk.Advance(time.Second)
	if _, ok, _ := a.Get("k"); ok {
		t.Fatal("near cache outlived the delete")
	}
	if a.Near().Len() != 0 {
		t.Fatal("entry kept after a miss")
	}
}

func TestOwnWriteInvalidatesNearCacheImmediately(t *testing.T) {
	clk, nodes := cluster(100)
	a := client(t, clk, nodes, &NearConfig{Capacity: 2, HotAfter: 1, RevalidateAfter: time.Hour}, NewCounter(0))
	_ = a.Set("k", "v1", 0)
	a.Get("k")
	_ = a.Set("k", "v2", 0)
	if v, _, _ := a.Get("k"); v != "v2" {
		t.Fatalf("read-your-writes broken: %s", v)
	}
}

func TestNearCacheHotCounterIsBounded(t *testing.T) {
	n := newNearCache(NearConfig{Capacity: 1, HotAfter: 0}, NewFakeClock(t0))
	for i := 0; i < 100; i++ {
		n.recordRead(key(i))
	}
	if len(n.counts) > 17 {
		t.Fatalf("counter map grew to %d", len(n.counts))
	}
	n.put("x", "v", 1, n.generation("x"))
	n.revalidated("x", 2) // wrong version: ignored
	n.revalidated("y", 1) // absent: ignored
	if _, fresh, ok := n.lookup("x"); !ok || fresh {
		t.Fatal("RevalidateAfter 0 means never fresh")
	}
}

// The nodes are up and refuse the value: that is not an outage.
func TestClientReportsARefusalAsItIs(t *testing.T) {
	store := func() *Store { return NewMemoryStore(MemoryConfig{MaxBytes: 1 << 20, PageBytes: 64 << 10}, nil) }
	c, err := NewClient(Config{Nodes: map[string]NodeAPI{"a": NewNodeWithStore("a", store()), "b": NewNodeWithStore("b", store())},
		Versions: NewCounter(0)})
	if err != nil {
		t.Fatal(err)
	}
	if err := c.Set("k", strings.Repeat("x", 70<<10), 0); !errors.Is(err, ErrTooLarge) || errors.Is(err, ErrAllReplicasDown) {
		t.Fatalf("err %v", err)
	}
	if st := c.Stats(); st.Failovers != 0 || st.Errors != 1 {
		t.Fatalf("stats %+v", st)
	}
}
