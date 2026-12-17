//go:build integration

// Cluster mode over real HTTP: server-side primary/replica replication, a
// gossip failure detector on a virtual clock, the coordinator removing a
// dead primary and promoting its replica, the old primary coming back and
// being fenced and emptied, and the real-HTTP half of make load-test.
//
// Author: Animesh Kumar Dubey
package integration

import (
	"errors"
	"fmt"
	"io"
	"net/http"
	"strings"
	"testing"
	"time"

	dcache "tutorials/system-design/distributed-cache"
	"tutorials/system-design/distributed-cache/internal/scenarios"
	"tutorials/system-design/distributed-cache/internal/sim"
)

type liveCluster struct {
	clock  *dcache.FakeClock
	nodes  map[string]*dcache.Node
	addrs  map[string]string
	coord  *dcache.Coordinator
	gossip *dcache.Gossip
}

// startLiveCluster starts three nodes on OS-chosen ports in cluster mode
// with synchronous replication and replication factor 2.
func startLiveCluster(t *testing.T) *liveCluster {
	t.Helper()
	c := &liveCluster{clock: dcache.NewFakeClock(scenarios.Start), nodes: map[string]*dcache.Node{}, addrs: map[string]string{}}
	members := map[string]dcache.Member{}
	for _, name := range []string{"a", "b", "c"} {
		n := dcache.NewNode(name, 1000, c.clock)
		n.ConfigureCluster(dcache.ClusterNodeConfig{})
		url, err := n.Start("")
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { _ = n.Stop() })
		c.nodes[name], c.addrs[name] = n, url
		members[name] = dcache.NewHTTPNode(url, nil)
	}
	c.coord = dcache.NewCoordinator(dcache.CoordinatorConfig{Replication: 2, Mode: dcache.Sync, Clock: c.clock, Addrs: c.addrs}, members)
	if missed := c.coord.Publish(); len(missed) != 0 {
		t.Fatalf("could not publish to %v", missed)
	}
	c.gossip = dcache.NewGossip([]string{"a", "b", "c"}, dcache.GossipConfig{Seed: 1}, c.clock.Now())
	return c
}

// detect runs gossip rounds every 200 ms of virtual time, with the
// coordinator acting on the verdicts, until member is removed.
func (c *liveCluster) detect(t *testing.T, member string) time.Duration {
	t.Helper()
	for elapsed := time.Duration(0); elapsed < 10*time.Second; elapsed += 200 * time.Millisecond {
		c.clock.Advance(200 * time.Millisecond)
		c.gossip.Tick(c.clock.Now())
		c.coord.Tick(func(name string) dcache.MemberState { return c.gossip.Verdict(name, c.clock.Now()) })
		for _, m := range c.coord.Map().Members {
			if m == member {
				goto next
			}
		}
		return elapsed + 200*time.Millisecond
	next:
	}
	t.Fatalf("%s was never removed", member)
	return 0
}

func (c *liveCluster) client(t *testing.T, from string) *dcache.ClusterClient {
	t.Helper()
	cl, err := dcache.NewClusterClient(dcache.ClusterClientConfig{
		MapSource: dcache.NewHTTPNode(c.addrs[from], nil).FetchMap, Clock: c.clock, RefreshEvery: 500 * time.Millisecond,
	})
	if err != nil {
		t.Fatal(err)
	}
	return cl
}

func keysWithPrimary(m dcache.ClusterMap, primary string, n int) []string {
	var out []string
	for i := 0; len(out) < n; i++ {
		k := fmt.Sprintf("user:%d", i)
		if m.Owners(k)[0] == primary {
			out = append(out, k)
		}
	}
	return out
}

func scrape(t *testing.T, url string) string {
	t.Helper()
	resp, err := http.Get(url + "/metrics")
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	body, _ := io.ReadAll(resp.Body)
	return string(body)
}

// A primary crashes: gossip declares it dead, the coordinator removes it
// (epoch 2) and its replicas become primaries. With synchronous
// replication every acknowledged write is still readable.
func TestClusterFailoverOverHTTP(t *testing.T) {
	c := startLiveCluster(t)
	client := c.client(t, "c")
	keys := keysWithPrimary(c.coord.Map(), "a", 20)
	for i, k := range keys {
		if err := client.SetAt(k, "v-"+k, uint64(i+1), time.Hour); err != nil {
			t.Fatal(err)
		}
	}

	if err := c.nodes["a"].Stop(); err != nil {
		t.Fatal(err)
	}
	c.gossip.SetUp("a", false)
	took := c.detect(t, "a")
	if took < 2*time.Second || took > 3*time.Second {
		t.Fatalf("detection took %v, want between the 2 s dead timeout and one gossip period more", took)
	}
	if m := c.coord.Map(); m.Epoch != 2 || strings.Join(m.Members, ",") != "b,c" {
		t.Fatalf("map after removal: %+v", m)
	}

	c.clock.Advance(time.Second) // past RefreshEvery: the client reloads the map
	for _, k := range keys {
		v, ok, err := client.Get(k)
		if err != nil || !ok || v != "v-"+k {
			t.Fatalf("%s after failover: %q %v %v (sync replication must not lose acked writes)", k, v, ok, err)
		}
	}
	if err := client.SetAt(keys[0], "after", 100, time.Hour); err != nil {
		t.Fatalf("write after promotion: %v", err)
	}
	if st := client.Stats(); st.ReadErrors != 0 || st.WriteErrors != 0 {
		t.Fatalf("client errors after failover: %+v", st)
	}
	for _, name := range []string{"b", "c"} {
		if text := scrape(t, c.addrs[name]); !strings.Contains(text, `dcache_cluster_epoch{node="`+name+`"} 2`+"\n") {
			t.Fatalf("%s /metrics does not show epoch 2", name)
		}
	}
}

// The old primary comes back on its old address with its old data. Its
// lease ran out, so it refuses writes stamped with its old epoch; when the
// coordinator adds it again it empties itself instead of serving data it
// missed while it was out.
func TestRestartedOldPrimaryIsFencedAndEmptied(t *testing.T) {
	c := startLiveCluster(t)
	client := c.client(t, "b")
	k := keysWithPrimary(c.coord.Map(), "a", 1)[0]
	if err := client.SetAt(k, "v1", 1, time.Hour); err != nil {
		t.Fatal(err)
	}
	oldAddr := c.nodes["a"].Addr()
	_ = c.nodes["a"].Stop()
	c.gossip.SetUp("a", false)
	c.detect(t, "a")
	c.clock.Advance(time.Second)
	if err := client.SetAt(k, "v2", 2, time.Hour); err != nil {
		t.Fatal(err)
	}

	if _, err := c.nodes["a"].Start(oldAddr); err != nil {
		t.Fatal(err)
	}
	oldA := dcache.NewHTTPNode(c.addrs["a"], nil)
	if r, _ := oldA.Get(k, 0); r.Value != "v1" {
		t.Fatalf("a should still hold its pre-crash copy before it rejoins, got %+v", r)
	}
	err := oldA.ClusterSet(k, "zombie", 3, time.Hour, 1)
	if !errors.Is(err, dcache.ErrLeaseExpired) {
		t.Fatalf("old primary accepted a write with its old epoch: %v", err)
	}

	c.gossip.SetUp("a", true)
	if _, err := c.coord.Join("a", oldA, dcache.JoinOptions{Addr: c.addrs["a"]}); err != nil {
		t.Fatal(err)
	}
	if st := c.nodes["a"].ReplStats(); st.Wiped == 0 || c.nodes["a"].Store().Stats().Keys != 0 {
		t.Fatalf("rejoined node kept its old data: %+v keys=%d", st, c.nodes["a"].Store().Stats().Keys)
	}
	c.clock.Advance(time.Second)
	if v, ok, err := client.Get(k); err != nil || (ok && v != "v2") {
		t.Fatalf("read after rejoin: %q %v %v (v1 would be a stale read)", v, ok, err)
	}
}

// The real-HTTP half of make load-test, small: correctness only.
func TestLoadTestRealHTTPRunAddsUp(t *testing.T) {
	res, err := sim.RunHTTP(8, 2000)
	if err != nil {
		t.Fatal(err)
	}
	if err := res.Check(); err != nil {
		t.Fatal(err)
	}
}
