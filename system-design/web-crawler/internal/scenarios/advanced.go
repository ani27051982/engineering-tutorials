// The scenarios behind the advanced golden files: the Bloom filter's false
// positive rate against its memory, the Mercator frontier's dispatch order,
// the distributed frontier through a join, a crash and a cut-off node,
// adaptive politeness and the DNS cache, crawler traps, recrawl scheduling
// with conditional GET, and the load-test simulation.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"context"
	"errors"
	"fmt"
	"math"
	"math/rand/v2"
	"net/http"
	"sort"
	"time"

	crawler "tutorials/system-design/web-crawler"
	"tutorials/system-design/web-crawler/internal/sim"
)

// Advanced returns the advanced golden files.
func Advanced() Golden {
	return Golden{
		"bloom_filter":         BloomFilter(),
		"mercator_frontier":    MercatorFrontier(),
		"distributed_frontier": DistributedFrontier(),
		"politeness_adaptive":  PolitenessAdaptive(),
		"traps":                Traps(),
		"recrawl":              Recrawl(),
		"load_test_simulation": LoadTestSimulation(),
	}
}

func pct(a, b int) float64 {
	if b == 0 {
		return 0
	}
	return math.Round(10000*float64(a)/float64(b)) / 100
}

// BloomRow is one filter size.
type BloomRow struct {
	BitsPerURL   int     `json:"bits_per_url"`
	K            int     `json:"k"`
	Bytes        int     `json:"bytes"`
	MeasuredPct  float64 `json:"measured_fp_pct"`
	ExpectedPct  float64 `json:"expected_fp_pct"`
	StoreReads   int     `json:"store_reads_per_100k_new"` // new URLs that needed the exact store
	LostIfAlone  int     `json:"lost_if_bloom_only"`       // new URLs a Bloom-only seen test drops
	ExactKBytes  int     `json:"exact_store_kib"`          // the same URLs as 8-byte fingerprints
	StringsKByte int     `json:"strings_kib"`              // the same URLs as strings (characters and 16-byte headers)
}

// BloomFilter fills filters of several sizes with 100,000 URLs, then asks
// about 100,000 URLs never added.
func BloomFilter() map[string]any {
	const n = 100_000
	u := func(i int) string { return fmt.Sprintf("http://h%d.test/a/%d", i%1009, i) }
	strBytes := 0
	for i := 0; i < n; i++ {
		strBytes += len(u(i)) + 16 // string header
	}
	var rows []BloomRow
	for _, bits := range []int{4, 6, 8, 10, 12, 16} {
		b := crawler.NewBloomFilter(n, float64(bits))
		for i := 0; i < n; i++ {
			b.Add(u(i))
		}
		fp := 0
		for i := n; i < 2*n; i++ {
			if b.MayContain(u(i)) {
				fp++
			}
		}
		only := crawler.NewSeenTest(n, float64(bits))
		only.BloomOnly = true
		for i := 0; i < n; i++ {
			only.Add(u(i))
		}
		rows = append(rows, BloomRow{BitsPerURL: bits, K: b.K(), Bytes: b.Bytes(), MeasuredPct: pct(fp, n),
			ExpectedPct: math.Round(b.ExpectedFPR(n)*10000) / 100, StoreReads: fp, LostIfAlone: only.Stats.LostURLs,
			ExactKBytes: n * 8 / 1024, StringsKByte: strBytes / 1024})
	}
	// A crawl-like stream: every URL is found 4 times on average.
	s := crawler.NewSeenTest(n, 10)
	r := rand.New(rand.NewPCG(1, 2))
	newURLs := 0
	for i := 0; i < 4*n; i++ {
		x := i / 4
		if i%4 != 0 {
			x = r.IntN(i/4 + 1)
		}
		if s.Add(u(x)) {
			newURLs++
		}
	}
	return map[string]any{"urls": n, "queries": n, "rows": rows,
		"stream": map[string]any{"checks": s.Stats.Checks, "new_urls": newURLs, "stats": s.Stats,
			"store_reads_pct": pct(s.Stats.StoreLookups, s.Stats.Checks)}}
}

// Dispatch is one URL handed out by a frontier.
type Dispatch struct {
	AtMs     int64  `json:"at_ms"`
	Host     string `json:"host"`
	URL      string `json:"url"`
	Priority int    `json:"priority"`
}

// MercatorFrontier queues URLs of three priorities on four hosts with two
// back queues, and records the dispatch order (each fetch takes 200 ms,
// each host waits 1 s after a fetch).
func MercatorFrontier() map[string]any {
	f := crawler.NewMercatorFrontier(crawler.MercatorConfig{Priorities: 3, BackQueues: 2})
	push := func(host string, n, prio int) {
		f.Push(crawler.Item{URL: fmt.Sprintf("http://%s/%d", host, n), Host: host, Priority: prio})
	}
	for i := 1; i <= 3; i++ {
		push("news.test", i, 0)
		push("blog.test", i, 1)
		push("shop.test", i, 2)
	}
	push("wiki.test", 1, 0)
	push("wiki.test", 2, 0)
	clk := Start
	var out []Dispatch
	type busy struct {
		host string
		done time.Time
	}
	var inflight []busy
	for f.Len() > 0 || len(inflight) > 0 {
		for {
			it, ok := f.Pop(clk)
			if !ok {
				break
			}
			out = append(out, Dispatch{clk.Sub(Start).Milliseconds(), it.Host, it.URL, it.Priority})
			inflight = append(inflight, busy{it.Host, clk.Add(200 * time.Millisecond)})
		}
		// Advance to the next event: a fetch ending or a host becoming ready.
		next := time.Time{}
		for _, b := range inflight {
			if next.IsZero() || b.done.Before(next) {
				next = b.done
			}
		}
		if t, ok := f.NextReady(); ok && (next.IsZero() || t.Before(next)) && t.After(clk) {
			next = t
		}
		if next.IsZero() {
			break
		}
		clk = next
		kept := inflight[:0]
		for _, b := range inflight {
			if !b.done.After(clk) {
				f.Done(b.host, clk.Add(time.Second))
			} else {
				kept = append(kept, b)
			}
		}
		inflight = kept
	}
	return map[string]any{"priorities": 3, "weights": []int{4, 2, 1}, "back_queues": 2, "fetch_ms": 200,
		"delay_ms": 1000, "dispatch": out, "elapsed_ms": clk.Sub(Start).Milliseconds()}
}

// miniWeb and driver: a small cluster run on a 50 ms tick, used by
// DistributedFrontier (the same model as cluster_test.go).
type miniWeb struct {
	hosts, pages int
	delay        time.Duration
	latency      time.Duration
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

type miniRun struct {
	c        *crawler.Cluster
	web      miniWeb
	now      time.Time
	hooks    map[time.Duration]func(*miniRun)
	crashed  map[string]bool
	cutOff   map[string]bool
	flights  []miniFlight
	requests map[string][]time.Time // host -> request starts
	commits  map[string]int
	fenced   int
}

type miniFlight struct {
	l    crawler.Lease
	done time.Time
}

func newMiniRun(cfg crawler.ClusterConfig, web miniWeb) *miniRun {
	cfg.RobotsDelay = func(string) (time.Duration, bool) { return web.delay, true }
	cfg.Politeness.MinDelay = web.delay
	if cfg.ExpectedURLs == 0 {
		cfg.ExpectedURLs = 1000
	}
	return &miniRun{c: crawler.NewCluster(cfg, Start), web: web, now: Start, hooks: map[time.Duration]func(*miniRun){},
		crashed: map[string]bool{}, cutOff: map[string]bool{}, requests: map[string][]time.Time{}, commits: map[string]int{}}
}

func (m *miniRun) run(limit time.Duration) {
	for ; m.now.Sub(Start) <= limit; m.now = m.now.Add(50 * time.Millisecond) {
		if h, ok := m.hooks[m.now.Sub(Start)]; ok {
			h(m)
		}
		for _, n := range m.c.NodeNames() {
			if !m.cutOff[n] {
				m.c.Heartbeat(n, m.now)
			}
		}
		sort.SliceStable(m.flights, func(i, j int) bool { return m.flights[i].done.Before(m.flights[j].done) })
		kept := m.flights[:0]
		var due []miniFlight
		for _, f := range m.flights {
			if f.done.After(m.now) {
				kept = append(kept, f)
			} else {
				due = append(due, f)
			}
		}
		m.flights = kept
		for _, f := range due {
			if m.crashed[f.l.Node] {
				continue
			}
			out := crawler.Outcome{Status: 200, Latency: m.web.latency, Links: m.web.links(f.l.Item.URL)}
			if err := m.c.Complete(f.l, out, f.done); err != nil {
				if !errors.Is(err, crawler.ErrFenced) {
					panic(err)
				}
				m.fenced++
				continue
			}
			m.commits[f.l.Item.URL]++
		}
		for _, n := range m.c.NodeNames() {
			busy := 0
			for _, f := range m.flights {
				if f.l.Node == n {
					busy++
				}
			}
			for ; busy < 2; busy++ {
				l, ok := m.c.Next(n, m.now)
				if !ok {
					break
				}
				m.requests[l.Item.Host] = append(m.requests[l.Item.Host], m.now)
				m.flights = append(m.flights, miniFlight{l, m.now.Add(m.web.latency)})
			}
		}
	}
}

// summary of a mini run as the hosts and the index saw it.
func (m *miniRun) summary() map[string]any {
	requests, twice, minGap := 0, 0, time.Duration(math.MaxInt64)
	maxIn10s := 0
	for _, reqs := range m.requests {
		requests += len(reqs)
		lo := 0
		for i := range reqs {
			if i > 0 && reqs[i].Sub(reqs[i-1]) < minGap {
				minGap = reqs[i].Sub(reqs[i-1])
			}
			for reqs[i].Sub(reqs[lo]) >= 10*time.Second {
				lo++
			}
			maxIn10s = max(maxIn10s, i-lo+1)
		}
	}
	missing := 0
	for h := 0; h < m.web.hosts; h++ {
		for p := 0; p < m.web.pages; p++ {
			switch m.commits[m.web.url(h, p)] {
			case 0:
				missing++
			case 1:
			default:
				twice++
			}
		}
	}
	pending, held := m.c.Audit()
	if minGap == time.Duration(math.MaxInt64) {
		minGap = 0
	}
	return map[string]any{"pages": m.web.hosts * m.web.pages, "requests": requests, "committed_twice": twice,
		"never_committed": missing, "fenced": m.fenced, "lost": pending - held, "min_gap_ms": minGap.Milliseconds(),
		"busiest_host_requests_in_10s": maxIn10s, "stats": m.c.Stats()}
}

func owners(r *crawler.HostRing, hosts int) map[string]int {
	out := map[string]int{}
	for i := 0; i < hosts; i++ {
		out[r.Owner(fmt.Sprintf("host%d.test", i))]++
	}
	return out
}

// DistributedFrontier: ownership on the rendezvous ring, a crawl through a
// join and a crash, a cut-off node with and without fencing, and host
// against URL partitioning on one big host.
func DistributedFrontier() map[string]any {
	const hosts = 10_000
	four := crawler.NewHostRing("n1", "n2", "n3", "n4")
	five := crawler.NewHostRing("n1", "n2", "n3", "n4", "n5")
	noN2 := crawler.NewHostRing("n1", "n3", "n4", "n5")
	movedJoin, movedDeath := 0, 0
	for i := 0; i < hosts; i++ {
		h := fmt.Sprintf("host%d.test", i)
		if four.Owner(h) != five.Owner(h) {
			movedJoin++
		}
		if five.Owner(h) != noN2.Owner(h) {
			movedDeath++
		}
	}
	ring := map[string]any{"hosts": hosts, "four_nodes": owners(four, hosts), "after_n5_joins": owners(five, hosts),
		"moved_on_join": movedJoin, "after_n2_dies": owners(noN2, hosts), "moved_on_death": movedDeath}

	web := miniWeb{hosts: 24, pages: 15, delay: time.Second, latency: 200 * time.Millisecond}
	churn := newMiniRun(crawler.ClusterConfig{Nodes: []string{"n1", "n2", "n3"}, Seed: 1}, web)
	churn.c.Seed([]string{web.url(0, 0)}, Start)
	churn.hooks[4*time.Second] = func(m *miniRun) { _ = m.c.Join("n4", m.now) }
	churn.hooks[8*time.Second] = func(m *miniRun) { m.c.Crash("n2"); m.crashed["n2"] = true }
	churn.hooks[11*time.Second] = func(m *miniRun) { _ = m.c.RemoveNode("n2", m.now) }
	churn.run(5 * time.Minute)

	zombie := func(noFencing bool) map[string]any {
		w := miniWeb{hosts: 6, pages: 10, delay: time.Second, latency: 6 * time.Second}
		m := newMiniRun(crawler.ClusterConfig{Nodes: []string{"n1", "n2"}, NoFencing: noFencing,
			FetchTimeout: 10 * time.Second, Seed: 1}, w)
		m.c.Seed([]string{w.url(0, 0), w.url(1, 0), w.url(2, 0)}, Start)
		m.hooks[time.Second] = func(m *miniRun) { m.cutOff["n1"] = true }
		m.hooks[5*time.Second] = func(m *miniRun) { _ = m.c.RemoveNode("n1", m.now) }
		m.run(10 * time.Minute)
		s := m.summary()
		s["fencing"] = !noFencing
		return s
	}

	partition := func(mode crawler.PartitionMode) map[string]any {
		w := miniWeb{hosts: 1, pages: 60, delay: 2 * time.Second, latency: 100 * time.Millisecond}
		m := newMiniRun(crawler.ClusterConfig{Nodes: []string{"n1", "n2", "n3", "n4"}, Partition: mode}, w)
		m.c.Seed([]string{w.url(0, 0)}, Start)
		m.run(3 * time.Minute)
		s := m.summary()
		s["partition"] = string(mode)
		s["crawl_delay_ms"] = w.delay.Milliseconds()
		return s
	}

	return map[string]any{
		"ring": ring,
		"join_and_crash": map[string]any{"nodes": []string{"n1", "n2", "n3"}, "join": "n4 at 4 s",
			"crash": "n2 at 8 s, declared dead at 11 s", "result": churn.summary()},
		"cut_off_node": []map[string]any{zombie(false), zombie(true)},
		"partitioning": []map[string]any{partition(crawler.PartitionByHost), partition(crawler.PartitionByURL)},
	}
}

// PolitenessStep is one response from a host and what the crawler did.
type PolitenessStep struct {
	AtMs        int64  `json:"at_ms"`
	Status      int    `json:"status"`
	LatencyMs   int64  `json:"latency_ms"`
	RetryAfterS int    `json:"retry_after_s,omitempty"`
	DelayMs     int64  `json:"delay_ms"`
	NextInMs    int64  `json:"next_in_ms"`
	Strikes     int    `json:"strikes"`
	Note        string `json:"note"`
}

// PolitenessAdaptive feeds one host a story of responses and records the
// delay, and runs the DNS cache over a crawl-like stream of lookups.
func PolitenessAdaptive() map[string]any {
	p := crawler.NewPoliteness(crawler.PolitenessConfig{})
	steps := []struct {
		status  int
		latency time.Duration
		retry   int
		note    string
	}{
		{200, 80 * time.Millisecond, 0, "fast server: the 1 s floor"},
		{200, 90 * time.Millisecond, 0, ""},
		{200, 600 * time.Millisecond, 0, "server slows down"},
		{200, 900 * time.Millisecond, 0, ""},
		{200, 1200 * time.Millisecond, 0, "4 x the smoothed latency"},
		{429, 100 * time.Millisecond, 30, "429 with Retry-After: 30"},
		{503, 100 * time.Millisecond, 0, "503 without Retry-After: back-off doubles"},
		{200, 300 * time.Millisecond, 0, "recovers: back-off halves"},
		{200, 200 * time.Millisecond, 0, ""},
		{200, 100 * time.Millisecond, 0, ""},
		{200, 100 * time.Millisecond, 0, "back to normal"},
	}
	now := Start
	var out []PolitenessStep
	for _, s := range steps {
		end := now.Add(s.latency)
		next := p.Observe("slow.test", end, s.latency, s.status, time.Duration(s.retry)*time.Second)
		out = append(out, PolitenessStep{AtMs: now.Sub(Start).Milliseconds(), Status: s.status, LatencyMs: s.latency.Milliseconds(),
			RetryAfterS: s.retry, DelayMs: p.Delay("slow.test").Milliseconds(), NextInMs: next.Sub(end).Milliseconds(),
			Strikes: p.Strikes("slow.test"), Note: s.note})
		now = next
	}

	// DNS: 20,000 fetches over 500 hosts (Zipf), 2 fetches per second.
	clk := crawler.NewFakeClock(Start)
	res := &countingResolver{}
	d := crawler.NewDNSCache(res, clk)
	r := rand.New(rand.NewPCG(3, 4))
	z := rand.NewZipf(r, 1.1, 1, 499)
	for i := 0; i < 20_000; i++ {
		host := fmt.Sprintf("h%d.test", z.Uint64())
		if i%997 == 0 {
			host = "dead-link.test" // a domain that does not resolve, linked again and again
		}
		_, _ = d.Lookup(context.Background(), host)
		clk.Advance(500 * time.Millisecond)
	}
	return map[string]any{"min_delay_ms": 1000, "latency_factor": 4, "steps": out,
		"dns": map[string]any{"fetches": 20_000, "hosts": 500, "ttl_s": 300, "negative_ttl_s": 60, "stats": d.Stats(),
			"resolver_calls": res.calls}}
}

type countingResolver struct{ calls int }

func (c *countingResolver) LookupHost(_ context.Context, host string) ([]string, error) {
	c.calls++
	if host == "dead-link.test" {
		return nil, errors.New("no such host")
	}
	return []string{"10.0.0.1"}, nil
}

// TrapVerdict is the guard's answer for one URL.
type TrapVerdict struct {
	Input   string `json:"input"`
	Cleaned string `json:"cleaned,omitempty"`
	Shape   string `json:"shape"`
	Verdict string `json:"verdict"`
}

// Traps runs the guard on typical trap URLs and crawls a trap site with
// and without it.
func Traps() map[string]any {
	g := crawler.NewTrapGuard(crawler.TrapConfig{MaxPerPattern: 3})
	var rows []TrapVerdict
	for _, u := range []string{
		"http://s.test/cart;jsessionid=8F2A1C?item=7",
		"http://s.test/list?PHPSESSID=ab12&page=2",
		"http://s.test/calendar?month=1&year=2026",
		"http://s.test/calendar?month=2&year=2026",
		"http://s.test/calendar?month=3&year=2026",
		"http://s.test/calendar?month=4&year=2026",
		"http://s.test/events/2026/07/14/",
		"http://s.test/docs/img/docs/img/docs/img/",
		"http://s.test/a/b/c/d/e/f/g/h/i/j/k/l/m/",
		"http://s.test/p1",
		"http://s.test/p2",
		"http://s.test/p3",
		"http://s.test/p4",
	} {
		v := TrapVerdict{Input: u}
		c := g.Clean(u)
		if c != u {
			v.Cleaned = c
		}
		v.Shape = crawler.Shape(c)
		v.Verdict = g.Structure(c)
		if v.Verdict == "" {
			v.Verdict = g.Admit(c)
		}
		if v.Verdict == "" {
			v.Verdict = "ok"
		}
		rows = append(rows, v)
	}
	crawl := func(traps *crawler.TrapConfig) map[string]any {
		res, err := crawler.Crawl(context.Background(), crawler.Config{Seeds: []string{"http://trap.test/"},
			Fetcher:  &crawler.HandlerFetcher{Hosts: map[string]http.Handler{"trap.test": trapSite{}}},
			MaxDepth: 1000, MaxPages: 200, Clock: crawler.NewFakeClock(Start), Traps: traps})
		if err != nil {
			panic(err)
		}
		real := 0
		for _, p := range res.Pages {
			if len(p.URL) >= len("http://trap.test/article-") && p.URL[:len("http://trap.test/article-")] == "http://trap.test/article-" {
				real++
			}
		}
		skipped := map[string]int{}
		for _, s := range res.Skipped {
			skipped[s.Reason]++
		}
		return map[string]any{"guard": traps != nil, "fetched": res.Stats.Fetched, "real_articles_fetched": real,
			"skipped_by_reason": skipped}
	}
	return map[string]any{"max_per_pattern": 3, "verdicts": rows,
		"crawl_budget_200": []map[string]any{crawl(nil), crawl(&crawler.TrapConfig{MaxPerPattern: 5})}}
}

// trapSite has 20 real articles and three traps on its home page: a
// session id on every link, an endless calendar and a relative link that
// nests forever.
type trapSite struct{}

func (trapSite) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "text/html")
	q := r.URL.Query()
	switch {
	case r.URL.Path == "/":
		fmt.Fprint(w, `<a href="/shop?sid=1">shop</a> <a href="/calendar?month=1">calendar</a> <a href="nest/">nest</a>`)
		for i := 1; i <= 20; i++ {
			fmt.Fprintf(w, ` <a href="/article-%d">article %d</a>`, i, i)
		}
	case r.URL.Path == "/shop":
		fmt.Fprintf(w, `<p>shop %s</p><a href="/shop?sid=%s0">again</a>`, q.Get("sid"), q.Get("sid"))
	case r.URL.Path == "/calendar":
		var m int
		_, _ = fmt.Sscanf(q.Get("month"), "%d", &m)
		fmt.Fprintf(w, `<p>month %d</p><a href="/calendar?month=%d">next month</a>`, m, m+1)
	case len(r.URL.Path) > len("/article-") && r.URL.Path[:len("/article-")] == "/article-":
		fmt.Fprintf(w, `<p>%s is a real article.</p>`, r.URL.Path)
	default:
		fmt.Fprintf(w, `<p>%s</p><a href="nest/">deeper</a>`, r.URL.Path)
	}
}

// RecrawlPolicyResult is one policy over the simulated two weeks.
type RecrawlPolicyResult struct {
	Name           string             `json:"name"`
	Fetches        int                `json:"fetches"`
	FetchesByClass map[string]int     `json:"fetches_by_class"`
	FreshPct       float64            `json:"fresh_pct"` // time-average share of pages whose copy is current
	FreshByClass   map[string]float64 `json:"fresh_pct_by_class"`
	ChangesSeen    int                `json:"changes_seen"`
	NotModified    int                `json:"not_modified"`
	MBConditional  float64            `json:"mb_with_conditional_get"`
	MBPlain        float64            `json:"mb_without"`
	SavedPct       float64            `json:"saved_pct"`
}

type recrawlClass struct {
	name  string
	count int
	every time.Duration
}

// Recrawl compares revisit policies on 1,000 pages over 14 days with the
// same budget of 1,000 fetches a day. ChangesPerVisit is set so that every
// policy uses the whole budget: a policy that makes fewer fetches would look
// worse only for that. steady_state is the same comparison without the noise
// of estimated rates and of two short weeks, from the formula.
func Recrawl() map[string]any {
	classes := []recrawlClass{{"news", 100, 6 * time.Hour}, {"blog", 300, 3 * 24 * time.Hour}, {"static", 600, 60 * 24 * time.Hour}}
	policies := []struct {
		name string
		p    crawler.RecrawlPolicy
	}{
		{"uniform, every page daily", crawler.RecrawlPolicy{Uniform: true, Initial: 24 * time.Hour}},
		{"proportional to change rate", crawler.RecrawlPolicy{Initial: 24 * time.Hour, Min: time.Hour,
			Max: 14 * 24 * time.Hour, ChangesPerVisit: 0.4}},
		{"square root of time between changes", crawler.RecrawlPolicy{Initial: 24 * time.Hour, Min: time.Hour,
			Max: 14 * 24 * time.Hour, ChangesPerVisit: 2.2, SquareRoot: true}},
	}
	var out []RecrawlPolicyResult
	for _, pol := range policies {
		out = append(out, runRecrawl(classes, pol.name, pol.p))
	}
	var cl []map[string]any
	for _, c := range classes {
		cl = append(cl, map[string]any{"class": c.name, "pages": c.count, "mean_change_every_h": c.every.Hours()})
	}
	return map[string]any{"days": 14, "budget_per_day": 1000, "page_kb": 60, "header_bytes": crawler.HeaderBytes,
		"classes": cl, "policies": out, "steady_state": SteadyState(classes, 1000)}
}

// SteadyRow is a schedule in its steady state, when every change rate is known.
type SteadyRow struct {
	Name         string             `json:"name"`
	VisitsPerDay map[string]float64 `json:"visits_per_page_per_day"`
	FreshPct     float64            `json:"fresh_pct"`
}

// SteadyState gives each class of pages f visits a day, budget in all, and
// computes the freshness: a page that changes l times a day at random and is
// visited every 1/f days is fresh f/l x (1 - e^(-l/f)) of the time.
func SteadyState(classes []recrawlClass, budget float64) []SteadyRow {
	rate := func(c recrawlClass) float64 { return 24 / c.every.Hours() }
	row := func(name string, visits func(l float64) float64) SteadyRow {
		used, pages := 0.0, 0.0
		for _, c := range classes {
			used += float64(c.count) * visits(rate(c))
			pages += float64(c.count)
		}
		r := SteadyRow{Name: name, VisitsPerDay: map[string]float64{}}
		fresh := 0.0
		for _, c := range classes {
			l := rate(c)
			f := visits(l) * budget / used // scaled to the budget
			r.VisitsPerDay[c.name] = math.Round(100*f) / 100
			fresh += float64(c.count) * f / l * (1 - math.Exp(-l/f))
		}
		r.FreshPct = math.Round(1000*fresh/pages) / 10
		return r
	}
	return []SteadyRow{
		row("uniform", func(float64) float64 { return 1 }),
		row("strictly proportional to change rate", func(l float64) float64 { return l }),
		row("square root of change rate", math.Sqrt),
		row("optimum", optimalVisits(classes, budget)),
	}
}

// optimalVisits finds the freshest schedule: every class gets visits until one
// more is worth the same everywhere. The worth of a visit, the slope of the
// freshness, is (1 - e^(-x) (1 + x)) / l with x = l/f; m is that common slope,
// found by bisection so that the visits add up to budget.
func optimalVisits(classes []recrawlClass, budget float64) func(l float64) float64 {
	bisect := func(lo, hi float64, tooLow func(x float64) bool) float64 {
		for i := 0; i < 100; i++ {
			if mid := (lo + hi) / 2; tooLow(mid) {
				lo = mid
			} else {
				hi = mid
			}
		}
		return (lo + hi) / 2
	}
	visits := func(m, l float64) float64 {
		return l / bisect(1e-9, 1e3, func(x float64) bool { return (1-math.Exp(-x)*(1+x))/l < m })
	}
	m := bisect(1e-9, 0.25, func(m float64) bool {
		used := 0.0
		for _, c := range classes {
			used += float64(c.count) * visits(m, 24/c.every.Hours())
		}
		return used > budget
	})
	return func(l float64) float64 { return visits(m, l) }
}

func runRecrawl(classes []recrawlClass, name string, pol crawler.RecrawlPolicy) RecrawlPolicyResult {
	const days, budget, pageBytes = 14, 1000, 60_000
	r := rand.New(rand.NewPCG(11, 12))
	type page struct {
		class   string
		rate    float64 // changes per hour
		live    int     // versions so far
		next    float64 // hour of the next change
		stored  int     // version the crawler has
		history crawler.PageHistory
	}
	var pages []*page
	for _, c := range classes {
		for i := 0; i < c.count; i++ {
			rate := 1 / c.every.Hours()
			pages = append(pages, &page{class: c.name, rate: rate, next: r.ExpFloat64() / rate})
		}
	}
	res := RecrawlPolicyResult{Name: name, FetchesByClass: map[string]int{}, FreshByClass: map[string]float64{}}
	var q crawler.RecrawlQueue
	// Day 0: everything was fetched once, spread over the first day.
	for i, p := range pages {
		at := Start.Add(time.Duration(i) * 24 * time.Hour / time.Duration(len(pages)))
		p.history.Observe(at, false)
		q.Schedule(fmt.Sprintf("%d", i), at.Add(pol.Interval(&p.history)))
	}
	freshSum := map[string]float64{}
	counts := map[string]int{}
	for _, c := range classes {
		counts[c.name] = c.count
	}
	samples := 0
	var plain, cond int64
	const stepsPerHour = 4
	quota := 0.0
	for step := stepsPerHour * 24; step < days*24*stepsPerHour; step++ {
		hour := float64(step) / stepsPerHour
		now := Start.Add(time.Duration(hour * float64(time.Hour)))
		for _, p := range pages { // changes up to now
			for p.next <= hour {
				p.live++
				p.next += r.ExpFloat64() / p.rate
			}
		}
		quota += float64(budget) / 24 / stepsPerHour
		for quota >= 1 {
			id, _, ok := q.PopDue(now)
			if !ok {
				break
			}
			quota--
			var i int
			_, _ = fmt.Sscanf(id, "%d", &i)
			p := pages[i]
			changed := p.live != p.stored
			p.stored = p.live
			p.history.Observe(now, changed)
			res.Fetches++
			res.FetchesByClass[p.class]++
			plain += pageBytes + crawler.HeaderBytes
			if changed {
				res.ChangesSeen++
				cond += pageBytes + crawler.HeaderBytes
			} else {
				res.NotModified++
				cond += crawler.HeaderBytes
			}
			q.Schedule(id, now.Add(pol.Interval(&p.history)))
		}
		if quota > 4 {
			quota = 4 // unused budget does not pile up
		}
		samples++
		for _, p := range pages {
			if p.stored == p.live {
				freshSum[p.class]++
			}
		}
	}
	total := 0.0
	for _, c := range classes {
		res.FreshByClass[c.name] = math.Round(1000*freshSum[c.name]/float64(samples*counts[c.name])) / 10
		total += freshSum[c.name]
	}
	res.FreshPct = math.Round(1000*total/float64(samples*len(pages))) / 10
	res.MBConditional = math.Round(float64(cond)/1e5) / 10
	res.MBPlain = math.Round(float64(plain)/1e5) / 10
	res.SavedPct = math.Round(1000*float64(plain-cond)/float64(plain)) / 10
	return res
}

// LoadTestSimulation runs the four load-test configs, and one node with more
// slots or more back queues.
func LoadTestSimulation() map[string]any {
	return map[string]any{"workload": sim.WorkloadSummary(sim.DefaultWorkload()), "results": sim.RunAll(),
		"one_node": sim.OneNodeLimits()}
}
