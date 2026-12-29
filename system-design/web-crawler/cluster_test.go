// Unit tests for cluster.go: rendezvous ownership, a cluster crawl through
// a join and a crash with nothing lost or committed twice, fencing of a cut
// off node, politeness under host and URL partitioning, and retries.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"errors"
	"fmt"
	"sort"
	"testing"
	"time"
)

func TestHostRingMovesOnlyTheChangedShare(t *testing.T) {
	three := NewHostRing("n1", "n2", "n3")
	four := NewHostRing("n1", "n2", "n3", "n4")
	moved, toNew := 0, 0
	count := map[string]int{}
	for i := 0; i < 10_000; i++ {
		h := fmt.Sprintf("host%d.test", i)
		a, b := three.Owner(h), four.Owner(h)
		count[b]++
		if a != b {
			moved++
			if b == "n4" {
				toNew++
			}
		}
	}
	if moved != toNew || moved < 2300 || moved > 2700 {
		t.Fatalf("moved %d, to the new node %d (want about 2,500, all to n4)", moved, toNew)
	}
	for n, c := range count {
		if c < 2200 || c > 2800 {
			t.Fatalf("%s owns %d of 10,000 hosts", n, c)
		}
	}
}

// miniWeb is a small site graph for cluster tests: hosts h0..h(H-1), each
// with P pages; page i links to pages i+1 and i+2 of its host and to page
// 0 of the next host.
type miniWeb struct {
	hosts, pages int
	delay        time.Duration
	latency      time.Duration
	// status, if set, answers instead of 200 (attempt counts from 1).
	status func(u string, attempt int) (int, time.Duration)
}

func (w miniWeb) url(h, p int) string { return fmt.Sprintf("http://h%d.test/p%d", h, p) }

func (w miniWeb) links(u string) []string {
	var h, p int
	_, _ = fmt.Sscanf(u, "http://h%d.test/p%d", &h, &p)
	var out []string
	for _, q := range []int{p + 1, p + 2} {
		if q < w.pages {
			out = append(out, w.url(h, q))
		}
	}
	if p == 0 {
		out = append(out, w.url((h+1)%w.hosts, 0))
	}
	return out
}

type fetchRec struct {
	url, node string
	at        time.Time
}

type driver struct {
	t         *testing.T
	c         *Cluster
	web       miniWeb
	now       time.Time
	slots     int
	inflight  []pendingFetch
	attempts  map[string]int
	fetches   []fetchRec      // every request that reached a host
	commits   map[string]int  // results the cluster accepted
	crashed   map[string]bool // in-flight results are lost
	cutOff    map[string]bool // no heartbeats, results still arrive (a zombie)
	hooks     map[time.Duration]func()
	fenceErrs int
}

type pendingFetch struct {
	l    Lease
	out  Outcome
	done time.Time
}

func newDriver(t *testing.T, cfg ClusterConfig, web miniWeb) *driver {
	if cfg.RobotsDelay == nil {
		cfg.RobotsDelay = func(string) (time.Duration, bool) { return web.delay, true }
	}
	cfg.Politeness.MinDelay = web.delay
	return &driver{t: t, c: NewCluster(cfg, t0), web: web, now: t0, slots: 2, attempts: map[string]int{},
		commits: map[string]int{}, crashed: map[string]bool{}, cutOff: map[string]bool{}, hooks: map[time.Duration]func(){}}
}

func (d *driver) run(limit time.Duration) {
	const tick = 50 * time.Millisecond
	for d.now.Sub(t0) <= limit {
		if h, ok := d.hooks[d.now.Sub(t0)]; ok {
			h()
		}
		for _, n := range d.c.NodeNames() {
			if !d.cutOff[n] {
				d.c.Heartbeat(n, d.now)
			}
		}
		// Deliver finished fetches in a fixed order.
		sort.SliceStable(d.inflight, func(i, j int) bool { return d.inflight[i].done.Before(d.inflight[j].done) })
		var keep []pendingFetch
		for _, p := range d.inflight {
			if p.done.After(d.now) {
				keep = append(keep, p)
				continue
			}
			if d.crashed[p.l.Node] {
				continue // the node died with the connection
			}
			if err := d.c.Complete(p.l, p.out, p.done); err != nil {
				if !errors.Is(err, ErrFenced) {
					d.t.Fatal(err)
				}
				d.fenceErrs++
				continue
			}
			if p.out.Status == 200 {
				d.commits[p.l.Item.URL]++
			}
		}
		d.inflight = keep
		for _, n := range d.c.NodeNames() {
			busy := 0
			for _, p := range d.inflight {
				if p.l.Node == n {
					busy++
				}
			}
			for busy < d.slots {
				l, ok := d.c.Next(n, d.now)
				if !ok {
					break
				}
				busy++
				d.attempts[l.Item.URL]++
				out := Outcome{Status: 200, Latency: d.web.latency, Links: d.web.links(l.Item.URL)}
				if d.web.status != nil {
					if st, ra := d.web.status(l.Item.URL, d.attempts[l.Item.URL]); st != 200 {
						out = Outcome{Status: st, Latency: d.web.latency, RetryAfter: ra}
					}
				}
				d.fetches = append(d.fetches, fetchRec{l.Item.URL, n, d.now})
				d.inflight = append(d.inflight, pendingFetch{l, out, d.now.Add(d.web.latency)})
			}
		}
		d.now = d.now.Add(tick)
	}
}

// minGap is the smallest time between two requests to one host.
func (d *driver) minGap() (time.Duration, string) {
	last := map[string]time.Time{}
	best, where := time.Duration(1<<62), ""
	for _, f := range d.fetches {
		h := HostOf(f.url)
		if p, ok := last[h]; ok && f.at.Sub(p) < best {
			best, where = f.at.Sub(p), h
		}
		last[h] = f.at
	}
	return best, where
}

func TestClusterCrawlThroughJoinAndCrashLosesAndRepeatsNothing(t *testing.T) {
	web := miniWeb{hosts: 24, pages: 15, delay: time.Second, latency: 200 * time.Millisecond}
	d := newDriver(t, ClusterConfig{Nodes: []string{"n1", "n2", "n3"}, ExpectedURLs: 1000, Seed: 1}, web)
	d.c.Seed([]string{web.url(0, 0)}, t0)
	d.hooks[4*time.Second] = func() {
		if err := d.c.Join("n4", d.now); err != nil {
			t.Fatal(err)
		}
	}
	d.hooks[8*time.Second] = func() { d.c.Crash("n2"); d.crashed["n2"] = true }
	d.hooks[11*time.Second] = func() {
		if err := d.c.RemoveNode("n2", d.now); err != nil {
			t.Fatal(err)
		}
	}
	d.run(5 * time.Minute)

	for h := 0; h < web.hosts; h++ {
		for p := 0; p < web.pages; p++ {
			if n := d.commits[web.url(h, p)]; n != 1 {
				t.Fatalf("%s committed %d times", web.url(h, p), n)
			}
		}
	}
	st := d.c.Stats()
	if st.Committed != web.hosts*web.pages || st.HostsMoved == 0 || st.HostsRecovered == 0 || st.Requeued == 0 {
		t.Fatalf("stats %+v", st)
	}
	if pending, held := d.c.Audit(); pending != 0 || held != 0 {
		t.Fatalf("audit: %d pending, %d held", pending, held)
	}
	// The crash re-sent the dead node's in-flight URLs: the host saw those
	// requests twice, but each page was committed once.
	if len(d.fetches) != st.Committed+st.Requeued {
		t.Fatalf("%d requests for %d commits and %d re-queued", len(d.fetches), st.Committed, st.Requeued)
	}
	if gap, host := d.minGap(); gap < web.delay {
		t.Fatalf("%s was contacted twice within %v", host, gap)
	}
}

// A node cut off from the cluster (not crashed) is declared dead while a
// fetch is in flight. Its result arrives late, after the URL was re-queued
// on the new owner, which waits FetchTimeout plus the delay before it
// contacts the host (so the host never has two requests in flight).
func runZombie(t *testing.T, noFencing bool) *driver {
	web := miniWeb{hosts: 6, pages: 10, delay: time.Second, latency: 6 * time.Second}
	cfg := ClusterConfig{Nodes: []string{"n1", "n2"}, ExpectedURLs: 1000, NoFencing: noFencing,
		FetchTimeout: 10 * time.Second, Seed: 1}
	d := newDriver(t, cfg, web)
	d.c.Seed([]string{web.url(0, 0), web.url(1, 0), web.url(2, 0)}, t0)
	d.hooks[time.Second] = func() { d.cutOff["n1"] = true }
	d.hooks[5*time.Second] = func() {
		if err := d.c.RemoveNode("n1", d.now); err != nil {
			t.Fatal(err)
		}
	}
	d.run(10 * time.Minute)
	return d
}

func TestFencingRejectsTheCutOffNodesLateResult(t *testing.T) {
	d := runZombie(t, false)
	if d.fenceErrs == 0 {
		t.Fatal("expected the zombie's results to be fenced")
	}
	for h := 0; h < d.web.hosts; h++ {
		for p := 0; p < d.web.pages; p++ {
			if n := d.commits[d.web.url(h, p)]; n != 1 {
				t.Fatalf("%s committed %d times", d.web.url(h, p), n)
			}
		}
	}
	if gap, host := d.minGap(); gap < d.web.delay {
		t.Fatalf("%s was contacted twice within %v", host, gap)
	}
}

func TestWithoutFencingTheCutOffNodeCommitsTwice(t *testing.T) {
	d := runZombie(t, true)
	dup := 0
	for _, n := range d.commits {
		if n > 1 {
			dup++
		}
	}
	if dup == 0 || d.fenceErrs != 0 {
		t.Fatalf("expected duplicate commits without fencing (dup %d, fenced %d)", dup, d.fenceErrs)
	}
}

func TestURLPartitioningBreaksPolitenessHostPartitioningKeepsIt(t *testing.T) {
	web := miniWeb{hosts: 1, pages: 60, delay: 2 * time.Second, latency: 100 * time.Millisecond}
	for _, mode := range []PartitionMode{PartitionByHost, PartitionByURL} {
		d := newDriver(t, ClusterConfig{Nodes: []string{"n1", "n2", "n3", "n4"}, Partition: mode, ExpectedURLs: 1000}, web)
		d.c.Seed([]string{web.url(0, 0)}, t0)
		d.run(3 * time.Minute)
		gap, _ := d.minGap()
		if mode == PartitionByHost && gap < web.delay {
			t.Fatalf("by host: gap %v < crawl delay", gap)
		}
		if mode == PartitionByURL && gap >= web.delay {
			t.Fatalf("by URL: expected requests closer than the crawl delay, min gap %v", gap)
		}
		if len(d.commits) != web.pages {
			t.Fatalf("%s: committed %d pages", mode, len(d.commits))
		}
	}
}

func TestHostPartitioningKeepsSameHostLinksLocal(t *testing.T) {
	web := miniWeb{hosts: 8, pages: 20, delay: time.Second, latency: 100 * time.Millisecond}
	d := newDriver(t, ClusterConfig{Nodes: []string{"n1", "n2", "n3", "n4"}, ExpectedURLs: 1000}, web)
	d.c.Seed([]string{web.url(0, 0)}, t0)
	d.run(2 * time.Minute)
	st := d.c.Stats()
	// Only the one cross-host link of page 0 can leave a node.
	if st.LinksRemote > web.hosts || st.LinksLocal < 10*st.LinksRemote {
		t.Fatalf("local %d remote %d", st.LinksLocal, st.LinksRemote)
	}
}

func TestOverloadedHostIsRetriedAfterRetryAfterThenGivenUp(t *testing.T) {
	web := miniWeb{hosts: 1, pages: 3, delay: time.Second, latency: 100 * time.Millisecond,
		status: func(u string, attempt int) (int, time.Duration) {
			switch {
			case u == "http://h0.test/p1" && attempt == 1:
				return 429, 20 * time.Second
			case u == "http://h0.test/p2":
				return 503, 0
			}
			return 200, 0
		}}
	d := newDriver(t, ClusterConfig{Nodes: []string{"n1"}, ExpectedURLs: 100, MaxAttempts: 3}, web)
	d.c.Seed([]string{web.url(0, 0)}, t0)
	d.run(5 * time.Minute)
	st := d.c.Stats()
	if d.commits["http://h0.test/p1"] != 1 || d.commits["http://h0.test/p2"] != 0 || st.GaveUp != 1 || st.Retries != 3 {
		t.Fatalf("commits %v stats %+v", d.commits, st)
	}
	// The 429 paused the whole host for Retry-After (20 s, plus up to 20% jitter).
	var p1 []time.Time
	for _, f := range d.fetches {
		p1 = append(p1, f.at)
	}
	if gap := p1[2].Sub(p1[1]); gap < 20*time.Second || gap > 24*time.Second+100*time.Millisecond {
		t.Fatalf("gap after the 429: %v (fetches %v)", gap, d.fetches)
	}
}

// A host that moves to a joining node takes its back-off along, so a server
// that is struggling does not get the full rate from its new owner.
func TestHandOffKeepsTheBackOff(t *testing.T) {
	c := NewCluster(ClusterConfig{Nodes: []string{"n1"}, ExpectedURLs: 100}, t0)
	c.Seed([]string{"http://a.test/1"}, t0)
	l, _ := c.Next("n1", t0)
	if err := c.Complete(l, Outcome{Status: 503, Latency: time.Millisecond}, t0); err != nil {
		t.Fatal(err)
	}
	for i := 2; c.Owner("a.test") == "n1"; i++ {
		if err := c.Join(fmt.Sprintf("n%d", i), t0); err != nil {
			t.Fatal(err)
		}
	}
	if d := c.nodes[c.Owner("a.test")].polite.Delay("a.test"); d != 2*time.Second {
		t.Fatalf("the new owner's delay is %v, want the doubled 2 s", d)
	}
	if _, ok := c.nodes["n1"].polite.hosts["a.test"]; ok {
		t.Fatal("the old owner still holds the host's state")
	}
}
