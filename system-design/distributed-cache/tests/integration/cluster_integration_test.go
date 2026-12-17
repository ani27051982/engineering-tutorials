//go:build integration

// Package integration runs the cache cluster over real HTTP on 127.0.0.1:
// three nodes on OS-chosen ports, the client talking to them through
// HTTPNode, nodes stopped and restarted, the near cache revalidating with
// conditional GETs, and cache-aside in front of the slow database. Run with
//
//	go test -tags integration ./tests/integration/
//
// Author: Animesh Kumar Dubey
package integration

import (
	"fmt"
	"strings"
	"sync"
	"testing"
	"time"

	dcache "tutorials/system-design/distributed-cache"
	"tutorials/system-design/distributed-cache/internal/scenarios"
)

// httpCluster is three real nodes on one fake clock.
type httpCluster struct {
	clock *dcache.FakeClock
	nodes map[string]*dcache.Node
	urls  map[string]string
}

func startCluster(t *testing.T, capacity int) *httpCluster {
	t.Helper()
	c := &httpCluster{clock: dcache.NewFakeClock(scenarios.Start), nodes: map[string]*dcache.Node{}, urls: map[string]string{}}
	for _, name := range []string{"a", "b", "c"} {
		n := dcache.NewNode(name, capacity, c.clock)
		url, err := n.Start("")
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { _ = n.Stop() })
		c.nodes[name], c.urls[name] = n, url
	}
	return c
}

func (c *httpCluster) client(t *testing.T, near *dcache.NearConfig, versions *dcache.Counter) *dcache.Client {
	t.Helper()
	apis := map[string]dcache.NodeAPI{}
	for name, url := range c.urls {
		apis[name] = dcache.NewHTTPNode(url, nil)
	}
	cl, err := dcache.NewClient(dcache.Config{Nodes: apis, Replication: 2, Versions: versions, Clock: c.clock, Near: near})
	if err != nil {
		t.Fatal(err)
	}
	return cl
}

func TestEveryKeyLivesOnItsTwoReplicasOverHTTP(t *testing.T) {
	c := startCluster(t, 1000)
	cl := c.client(t, nil, dcache.NewCounter(0))
	for i := 0; i < 200; i++ {
		k := fmt.Sprintf("key-%d", i)
		if err := cl.Set(k, "v"+k, time.Minute); err != nil {
			t.Fatal(err)
		}
	}
	total := 0
	for i := 0; i < 200; i++ {
		k := fmt.Sprintf("key-%d", i)
		for _, owner := range cl.Owners(k) {
			if e, ok := c.nodes[owner].Store().Get(k); !ok || e.Value != "v"+k {
				t.Fatalf("%s missing on replica %s", k, owner)
			}
		}
		if v, ok, err := cl.Get(k); err != nil || !ok || v != "v"+k {
			t.Fatalf("%s: %q %v %v", k, v, ok, err)
		}
	}
	for _, n := range c.nodes {
		total += n.Store().Stats().Keys
	}
	if total != 400 {
		t.Fatalf("stored %d copies, want 400", total)
	}
}

// Stopping a node (connection refused) fails reads over to the second
// replica; stopping two makes the keys they share unreachable; restarting
// one empty brings misses for its primary keys, which cache-aside reloads.
func TestFailoverAndRestartOverHTTP(t *testing.T) {
	c := startCluster(t, 1000)
	cl := c.client(t, nil, dcache.NewCounter(0))
	data := map[string]string{}
	for i := 0; i < 150; i++ {
		data[fmt.Sprintf("key-%d", i)] = fmt.Sprintf("row-%d", i)
	}
	db := dcache.NewSlowDB(data, 0, nil)
	aside := dcache.NewCacheAside(cl, db, time.Hour)
	for k := range data {
		if _, err := aside.Get(k); err != nil {
			t.Fatal(err)
		}
	}
	if db.Reads() != 150 {
		t.Fatalf("warm-up db reads %d", db.Reads())
	}

	addrB, addrC := c.nodes["b"].Addr(), c.nodes["c"].Addr()
	_ = c.nodes["b"].Stop()
	for k, want := range data {
		v, ok, err := cl.Get(k)
		if err != nil || !ok || v != want {
			t.Fatalf("%s with b down: %q %v %v", k, v, ok, err)
		}
	}

	_ = c.nodes["c"].Stop()
	unreachable := 0
	for k := range data {
		o := cl.Owners(k)
		both := strings.Contains("bc", o[0]) && strings.Contains("bc", o[1])
		_, _, err := cl.Get(k)
		if both != (err != nil) {
			t.Fatalf("%s owners %v: err %v", k, o, err)
		}
		if both {
			unreachable++
		}
	}
	if unreachable == 0 {
		t.Fatal("expected some keys to live only on b and c")
	}
	// Cache-aside still answers them, from the database.
	before := db.Reads()
	for k := range data {
		if v, err := aside.Get(k); err != nil || v != data[k] {
			t.Fatalf("%s: %q %v", k, v, err)
		}
	}
	if got := db.Reads() - before; got < unreachable {
		t.Fatalf("db served %d reads, want at least %d", got, unreachable)
	}

	// c comes back with its memory (it was only unreachable); b comes back
	// on the same address after a crash, empty.
	if _, err := c.nodes["c"].Start(addrC); err != nil {
		t.Fatalf("restart c: %v", err)
	}
	c.nodes["b"].Store().Wipe()
	if _, err := c.nodes["b"].Start(addrB); err != nil {
		t.Fatalf("restart b: %v", err)
	}
	primaryB := 0
	before = db.Reads()
	for k := range data {
		if cl.Owners(k)[0] == "b" {
			primaryB++
		}
		if _, err := aside.Get(k); err != nil {
			t.Fatal(err)
		}
	}
	if got := db.Reads() - before; got != primaryB {
		t.Fatalf("after b restarted empty, db reads %d, want one per b-primary key (%d)", got, primaryB)
	}
}

// The near cache revalidates over HTTP with If-None-Match and gets 304.
func TestNearCacheRevalidatesWithConditionalGET(t *testing.T) {
	c := startCluster(t, 100)
	versions := dcache.NewCounter(0)
	reader := c.client(t, &dcache.NearConfig{Capacity: 4, HotAfter: 1, RevalidateAfter: time.Second}, versions)
	writer := c.client(t, nil, versions)
	_ = writer.Set("hot", "v1", 0)
	for i := 0; i < 5; i++ {
		_, _, _ = reader.Get("hot")
	}
	c.clock.Advance(time.Second)
	if v, _, _ := reader.Get("hot"); v != "v1" {
		t.Fatalf("got %s", v)
	}
	_ = writer.Set("hot", "v2", 0)
	c.clock.Advance(time.Second)
	if v, _, _ := reader.Get("hot"); v != "v2" {
		t.Fatalf("got %s", v)
	}
	st := reader.Stats()
	if st.NearHits != 4 || st.NotModified != 1 || st.Revalidations != 2 {
		t.Fatalf("stats %+v", st)
	}
}

// Same workload, same results whether the nodes are reached in process or
// over HTTP: the transport changes nothing about caching behaviour.
func TestCacheAsideOverHTTPMatchesTheGoldenRun(t *testing.T) {
	golden := scenarios.CacheAside()["with_cache"].([]map[string]any)[1] // node capacity 20
	c := startCluster(t, 20)
	cl := c.client(t, nil, dcache.NewCounter(0))
	data := map[string]string{}
	for i := 0; i < 200; i++ {
		data[fmt.Sprintf("key-%d", i)] = fmt.Sprintf("row-%d", i)
	}
	db := dcache.NewSlowDB(data, 5*time.Millisecond, c.clock.Advance)
	aside := dcache.NewCacheAside(cl, db, time.Minute)
	for _, k := range scenarios.SkewedKeys(42, 7, 200, 2000) {
		if _, err := aside.Get(k); err != nil {
			t.Fatal(err)
		}
	}
	if st := aside.Stats(); st.Hits != golden["hits"] || db.Reads() != golden["db_reads"] {
		t.Fatalf("over HTTP: hits %d db %d; in process: %v", st.Hits, db.Reads(), golden)
	}
}

// Several clients at once, each with its own keys, over real sockets.
func TestConcurrentClientsOverHTTP(t *testing.T) {
	c := startCluster(t, 10000)
	versions := dcache.NewCounter(0)
	var wg sync.WaitGroup
	errs := make(chan error, 8)
	for w := 0; w < 8; w++ {
		wg.Add(1)
		go func(w int) {
			defer wg.Done()
			cl := c.client(t, &dcache.NearConfig{Capacity: 8, HotAfter: 2, RevalidateAfter: time.Second}, versions)
			for i := 0; i < 25; i++ {
				k := fmt.Sprintf("w%d-k%d", w, i)
				if err := cl.Set(k, k, 0); err != nil {
					errs <- err
					return
				}
				for j := 0; j < 3; j++ {
					if v, ok, err := cl.Get(k); err != nil || !ok || v != k {
						errs <- fmt.Errorf("%s: %q %v %v", k, v, ok, err)
						return
					}
				}
			}
		}(w)
	}
	wg.Wait()
	close(errs)
	for err := range errs {
		t.Fatal(err)
	}
}
