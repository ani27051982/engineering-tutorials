//go:build regression

// Regressions for the advanced part of the lesson: the claims each
// advanced golden file makes (so `make golden` cannot quietly turn one
// false), and one named test per bug the distributed frontier, the seen
// test, politeness, the trap guard and the recrawl policy once had.
//
// Author: Animesh Kumar Dubey
package regression

import (
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"testing"
	"time"

	crawler "tutorials/system-design/web-crawler"
	"tutorials/system-design/web-crawler/internal/scenarios"
)

func load(t *testing.T, name string) map[string]any {
	t.Helper()
	raw, err := os.ReadFile(filepath.Join("golden", name+".json"))
	if err != nil {
		t.Fatal(err)
	}
	var m map[string]any
	if err := json.Unmarshal(raw, &m); err != nil {
		t.Fatal(err)
	}
	return m
}

func num(m any, keys ...string) float64 {
	for _, k := range keys {
		m = m.(map[string]any)[k]
	}
	return m.(float64)
}

func list(m any, key string) []any { return m.(map[string]any)[key].([]any) }

// --- claims of the golden files ---------------------------------------

func TestGoldenBloomFilterMatchesTheFormulaAndNeverLosesWithTheStore(t *testing.T) {
	g := load(t, "bloom_filter")
	prev := 100.0
	for _, r := range list(g, "rows") {
		measured, expected := num(r, "measured_fp_pct"), num(r, "expected_fp_pct")
		if measured > expected*1.15+0.02 || measured < expected*0.85-0.02 {
			t.Fatalf("measured %.2f%% far from the formula's %.2f%%", measured, expected)
		}
		if measured >= prev {
			t.Fatal("more bits per URL must mean fewer false positives")
		}
		prev = measured
		if num(r, "lost_if_bloom_only") == 0 && num(r, "bits_per_url") < 16 {
			t.Fatal("a Bloom-only seen test should lose some new URLs")
		}
		if num(r, "bytes") >= num(r, "exact_store_kib")*1024 {
			t.Fatal("the filter should be smaller than the exact fingerprints")
		}
	}
	if num(g, "stream", "stats", "lost_urls") != 0 || num(g, "stream", "new_urls") != 100_000 {
		t.Fatal("with the exact store behind it, the seen test must accept every new URL once")
	}
}

func TestGoldenDistributedFrontierLosesAndRepeatsNothing(t *testing.T) {
	g := load(t, "distributed_frontier")
	ring := g["ring"]
	for _, k := range []string{"moved_on_join", "moved_on_death"} {
		if v := num(ring, k); v < 1500 || v > 2500 {
			t.Fatalf("%s = %v, want about a fifth of 10,000 hosts", k, v)
		}
	}
	res := g["join_and_crash"].(map[string]any)["result"]
	for _, k := range []string{"committed_twice", "never_committed", "lost"} {
		if num(res, k) != 0 {
			t.Fatalf("join and crash: %s = %v", k, num(res, k))
		}
	}
	if num(res, "min_gap_ms") < 1000 || num(res, "stats", "requeued") < 1 {
		t.Fatal("crawl delay broken, or the crash re-queued nothing")
	}
	cut := list(g, "cut_off_node")
	if num(cut[0], "committed_twice") != 0 || num(cut[0], "fenced") == 0 || num(cut[1], "committed_twice") == 0 {
		t.Fatal("fencing must turn double commits into rejected results")
	}
	parts := list(g, "partitioning")
	if num(parts[0], "min_gap_ms") < num(parts[0], "crawl_delay_ms") || num(parts[1], "min_gap_ms") >= num(parts[1], "crawl_delay_ms") {
		t.Fatal("host partitioning keeps the crawl delay, URL partitioning breaks it")
	}
}

func TestGoldenRecrawlSquareRootBeatsUniformAtTheSameBudget(t *testing.T) {
	g := load(t, "recrawl")
	ps := list(g, "policies")
	uniform, proportional, sqrt := ps[0], ps[1], ps[2]
	// The comparison is only fair if every policy makes the same number of
	// fetches: the 13 days after the first, 1,000 a day.
	for _, p := range ps {
		if n := num(p, "fetches"); n > 13*1000 || n < 0.99*13*1000 {
			t.Fatalf("%v made %v fetches, want the whole budget of 13,000 within 1%%", p.(map[string]any)["name"], n)
		}
		if num(p, "saved_pct") < 40 {
			t.Fatalf("%v: conditional GET saved too little", p)
		}
	}
	if num(sqrt, "fresh_pct") <= num(uniform, "fresh_pct") || num(sqrt, "fresh_pct") <= num(proportional, "fresh_pct") {
		t.Fatal("the square-root policy should be the freshest")
	}
	// In the long run, with every change rate known (Cho and Garcia-Molina).
	st := list(g, "steady_state")
	fresh := func(i int) float64 { return num(st[i], "fresh_pct") }
	if !(fresh(1) < fresh(0) && fresh(0) < fresh(2) && fresh(2) <= fresh(3)) {
		t.Fatalf("want strictly proportional < uniform < square root <= optimum, got %v", st)
	}
	for _, s := range st {
		v := s.(map[string]any)["visits_per_page_per_day"]
		if used := 100*num(v, "news") + 300*num(v, "blog") + 600*num(v, "static"); used < 990 || used > 1010 {
			t.Fatalf("%v spends %v visits a day, want the budget of 1,000", s, used)
		}
	}
}

// What limits one node: with 4 times the fetch slots it is no faster, with
// more back queues (hosts it works on at once) it is, until the slots are full.
func TestGoldenOneNodeIsLimitedByItsBackQueues(t *testing.T) {
	g := load(t, "load_test_simulation")
	one := list(g, "one_node")
	base, moreSlots, moreQueues := one[0], one[1], one[2]
	if num(base, "pages_per_s") != num(list(g, "results")[0], "pages_per_s") {
		t.Fatal("the first row should be the 1 node run of the load test")
	}
	if num(base, "busy_slots") > 0.75*num(base, "slots") || num(moreSlots, "pages_per_s") > 1.05*num(base, "pages_per_s") {
		t.Fatalf("the slots should not be the limit: %v %v", base, moreSlots)
	}
	if num(moreQueues, "pages_per_s") < 1.3*num(base, "pages_per_s") || num(moreQueues, "busy_slots") < 0.95*num(moreQueues, "slots") {
		t.Fatalf("more back queues should fill the slots: %v", moreQueues)
	}
}

func TestRegression_LoadTestSimulationShowsTheTradeOffs(t *testing.T) {
	rs := list(load(t, "load_test_simulation"), "results")
	one, four, sixteen, byURL := rs[0], rs[1], rs[2], rs[3]
	for _, r := range []any{one, four, sixteen} {
		for _, k := range []string{"duplicate_fetches", "lost_urls", "politeness_violations"} {
			if num(r, k) != 0 {
				t.Fatalf("%v: %s = %v", r.(map[string]any)["name"], k, num(r, k))
			}
		}
		if num(r, "host_max_qps") > 1.0 || num(r, "saved_pct") < 30 {
			t.Fatal("busiest host above 1 request/s, or conditional GET saved too little")
		}
	}
	if !(num(four, "pages_per_s") > 3*num(one, "pages_per_s")) {
		t.Fatal("4 nodes should be more than 3x one node")
	}
	if !(num(sixteen, "seconds_to_20k_new_pages") < num(four, "seconds_to_20k_new_pages")) {
		t.Fatal("16 nodes should reach 20,000 new pages sooner")
	}
	if num(byURL, "politeness_violations") == 0 || num(byURL, "host_max_qps") <= 1 {
		t.Fatal("URL partitioning should be shown breaking politeness")
	}
}

// --- named bugs --------------------------------------------------------

func cluster(t *testing.T, nodes ...string) *crawler.Cluster {
	t.Helper()
	return crawler.NewCluster(crawler.ClusterConfig{Nodes: nodes, Seed: 1, ExpectedURLs: 1000,
		RobotsDelay: func(string) (time.Duration, bool) { return time.Second, true }}, scenarios.Start)
}

// A URL leased by a node that then died used to vanish: the queue was in
// the dead node's memory and the URL was already "seen".
func TestRegression_InFlightURLLostWhenNodeDied(t *testing.T) {
	c := cluster(t, "n1", "n2", "n3")
	now := scenarios.Start
	c.Seed([]string{"http://a.test/", "http://a.test/next"}, now)
	owner := c.Owner("a.test")
	l, ok := c.Next(owner, now)
	if !ok {
		t.Fatal("no lease")
	}
	c.Crash(owner)
	if err := c.RemoveNode(owner, now.Add(2*time.Second)); err != nil {
		t.Fatal(err)
	}
	if pending, held := c.Audit(); pending != 2 || held != 2 {
		t.Fatalf("pending %d held %d, want both URLs back in a frontier", pending, held)
	}
	heir := c.Owner("a.test")
	if heir == owner {
		t.Fatal("host still on the dead node")
	}
	got := map[string]bool{}
	for at := now; at.Before(now.Add(2 * time.Minute)); at = at.Add(time.Second) {
		c.Heartbeat(heir, at)
		if l2, ok := c.Next(heir, at); ok {
			got[l2.Item.URL] = true
			if err := c.Complete(l2, crawler.Outcome{Status: 200}, at); err != nil {
				t.Fatal(err)
			}
		}
	}
	if !got[l.Item.URL] || len(got) != 2 {
		t.Fatalf("the survivor fetched %v", got)
	}
}

// A node cut off from the cluster used to commit its late result after
// its hosts had moved, so the page was committed twice.
func TestRegression_ZombieNodeCommittedAfterItsHostsMoved(t *testing.T) {
	c := cluster(t, "n1", "n2")
	now := scenarios.Start
	c.Seed([]string{"http://z.test/"}, now)
	owner := c.Owner("z.test")
	l, _ := c.Next(owner, now)
	if err := c.RemoveNode(owner, now.Add(5*time.Second)); err != nil {
		t.Fatal(err)
	}
	err := c.Complete(l, crawler.Outcome{Status: 200}, now.Add(6*time.Second))
	if !errors.Is(err, crawler.ErrFenced) || c.Stats().Committed != 0 {
		t.Fatalf("late result: err %v, committed %d", err, c.Stats().Committed)
	}
}

// A host used to move to a joining node while its old owner was still
// fetching from it, so the new owner sent a second concurrent request.
func TestRegression_HostMovedWhileBusyGotTwoConcurrentFetches(t *testing.T) {
	now := scenarios.Start
	// Find a host that n3 will take over from n1 or n2.
	var host string
	before, after := crawler.NewHostRing("n1", "n2"), crawler.NewHostRing("n1", "n2", "n3")
	for i := 0; host == ""; i++ {
		h := "h" + string(rune('a'+i%26)) + string(rune('a'+i/26)) + ".test"
		if after.Owner(h) == "n3" {
			host = h
		}
	}
	c := cluster(t, "n1", "n2")
	c.Seed([]string{"http://" + host + "/", "http://" + host + "/2"}, now)
	old := before.Owner(host)
	l, ok := c.Next(old, now)
	if !ok {
		t.Fatal("no lease")
	}
	if err := c.Join("n3", now.Add(100*time.Millisecond)); err != nil {
		t.Fatal(err)
	}
	if c.Owner(host) != old {
		t.Fatal("host moved while a fetch was in flight")
	}
	if _, ok := c.Next("n3", now.Add(5*time.Second)); ok {
		t.Fatal("the new node fetched the busy host")
	}
	if err := c.Complete(l, crawler.Outcome{Status: 200}, now.Add(200*time.Millisecond)); err != nil {
		t.Fatal(err)
	}
	if c.Owner(host) != "n3" {
		t.Fatal("host did not move once the fetch finished")
	}
	if _, ok := c.Next("n3", now.Add(500*time.Millisecond)); ok {
		t.Fatal("the host's crawl delay did not travel with it")
	}
}

// URL-hash partitioning used to spread one host over every node, each
// keeping its own crawl delay, so the host saw N times the allowed rate.
func TestRegression_URLHashPartitioningBrokeCrawlDelay(t *testing.T) {
	c := crawler.NewCluster(crawler.ClusterConfig{Nodes: []string{"n1", "n2", "n3", "n4"}, Partition: crawler.PartitionByURL,
		RobotsDelay: func(string) (time.Duration, bool) { return 2 * time.Second, true }}, scenarios.Start)
	var urls []string
	for i := 0; i < 20; i++ {
		urls = append(urls, "http://big.test/p"+string(rune('a'+i)))
	}
	c.Seed(urls, scenarios.Start)
	leased := 0
	for _, n := range c.NodeNames() {
		if _, ok := c.Next(n, scenarios.Start); ok {
			leased++
		}
	}
	if leased < 2 {
		t.Fatalf("expected the anti-pattern to lease the same host on several nodes at once, got %d", leased)
	}
	h := crawler.NewCluster(crawler.ClusterConfig{Nodes: []string{"n1", "n2", "n3", "n4"},
		RobotsDelay: func(string) (time.Duration, bool) { return 2 * time.Second, true }}, scenarios.Start)
	h.Seed(urls, scenarios.Start)
	leased = 0
	for _, n := range h.NodeNames() {
		if _, ok := h.Next(n, scenarios.Start); ok {
			leased++
		}
	}
	if leased != 1 {
		t.Fatalf("host partitioning leased %d URLs of one host at once", leased)
	}
}

// The seen test once used the Bloom filter alone: every false positive
// was a new URL silently dropped.
func TestRegression_BloomFilterAloneDroppedNewURLs(t *testing.T) {
	for _, bloomOnly := range []bool{true, false} {
		s := crawler.NewSeenTest(1000, 4)
		s.BloomOnly = bloomOnly
		accepted := 0
		for i := 0; i < 3000; i++ {
			if s.Add("http://x.test/" + string(rune(0x4e00+i))) {
				accepted++
			}
		}
		if bloomOnly && accepted == 3000 {
			t.Fatal("an overfull Bloom-only filter should drop some URLs")
		}
		if !bloomOnly && (accepted != 3000 || s.Stats.LostURLs != 0) {
			t.Fatalf("with the exact store: accepted %d, lost %d", accepted, s.Stats.LostURLs)
		}
	}
}

// A 429 with Retry-After used to be retried after the normal delay,
// hammering a server that asked for a pause.
func TestRegression_RetryAfterIgnoredCausedRetryStorm(t *testing.T) {
	p := crawler.NewPoliteness(crawler.PolitenessConfig{})
	now := scenarios.Start
	next := p.Observe("busy.test", now, 50*time.Millisecond, 429, crawler.ParseRetryAfter("120", now))
	if next.Sub(now) < 120*time.Second {
		t.Fatalf("next request after %v, want at least the 120 s asked for", next.Sub(now))
	}
	next = p.Observe("busy.test", next, 50*time.Millisecond, 503, 0)
	if p.Delay("busy.test") < 2*time.Second {
		t.Fatal("a second overload in a row should back off further")
	}
}

// Session ids in links used to make every visit look like a new site.
func TestRegression_SessionIDCreatedEndlessDuplicates(t *testing.T) {
	g := crawler.NewTrapGuard(crawler.TrapConfig{})
	a := g.Clean("http://s.test/shop;jsessionid=AAA?x=1&sid=9")
	b := g.Clean("http://s.test/shop;jsessionid=BBB?sid=10&x=1")
	if a != b || a != "http://s.test/shop?x=1" {
		t.Fatalf("cleaned to %q and %q", a, b)
	}
	runs := list(load(t, "traps"), "crawl_budget_200")
	if num(runs[0], "fetched") != 200 || num(runs[1], "fetched") > 40 || num(runs[1], "real_articles_fetched") != 20 {
		t.Fatal("the guard should keep the budget for the real pages")
	}
}

// A back queue freed when it ran empty used to drop the host's next
// allowed time, so a new URL for that host went out at once.
func TestRegression_EmptiedBackQueueForgotTheHostsDelay(t *testing.T) {
	f := crawler.NewMercatorFrontier(crawler.MercatorConfig{})
	now := scenarios.Start
	f.Push(crawler.Item{URL: "http://a.test/1", Host: "a.test"})
	if _, ok := f.Pop(now); !ok {
		t.Fatal("pop")
	}
	f.Done("a.test", now.Add(time.Second))
	f.Push(crawler.Item{URL: "http://a.test/2", Host: "a.test"})
	if _, ok := f.Pop(now.Add(500 * time.Millisecond)); ok {
		t.Fatal("the host's delay was forgotten")
	}
	if _, ok := f.Pop(now.Add(time.Second)); !ok {
		t.Fatal("the URL should go out once the delay has passed")
	}
}

// The pattern cap once replaced every digit, so /p1, /p2, ... shared one
// pattern and a site's ordinary pages were capped like a calendar.
func TestRegression_PatternCapStoppedOrdinaryPagesWithIDs(t *testing.T) {
	g := crawler.NewTrapGuard(crawler.TrapConfig{MaxPerPattern: 3})
	for i := 1; i <= 50; i++ {
		u := "http://s.test/product-" + string(rune('a'+i%26)) + "x" + string(rune('0'+i%10))
		if v := g.Admit(u); v != "" {
			t.Fatalf("%s: %s", u, v)
		}
	}
	if crawler.Shape("http://s.test/item42/photo") != "/item42/photo" {
		t.Fatal("ids inside a segment are not a pattern")
	}
	if crawler.Shape("http://s.test/2026/07/?page=3") != "/#/#/?page=#" {
		t.Fatal("purely numeric parts are")
	}
}

// One quiet visit used to send a page straight to the longest interval,
// so a blog that changed every few days was checked every two weeks.
func TestRegression_QuietPageJumpedStraightToMaxInterval(t *testing.T) {
	p := crawler.RecrawlPolicy{Max: 30 * 24 * time.Hour}
	var h crawler.PageHistory
	h.Observe(scenarios.Start, false)
	h.Observe(scenarios.Start.Add(24*time.Hour), false)
	if d := p.Interval(&h); d >= 30*24*time.Hour || d < 24*time.Hour {
		t.Fatalf("after one quiet day the interval is %v", d)
	}
}
