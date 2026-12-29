// Package sim is a deterministic simulation of a crawler cluster on a
// virtual clock, the first half of make load-test.
//
// It drives the real code of this lesson: the Cluster (host partitioning,
// Mercator frontiers, the Bloom-backed seen test, fencing, rebalancing on
// join and crash), adaptive politeness with Retry-After, the trap guard,
// the DNS cache, the change-rate estimator and recrawl queue, and the
// metrics module's percentiles. What it models instead of measuring is the
// web: a synthetic graph of hosts with skewed sizes, latencies, crawl
// delays, rate limits, failures, calendar traps and pages that change at
// different rates. Nothing sleeps, so ten simulated minutes run in about
// a second and give the same numbers on every run (the golden file
// depends on that).
//
// Author: Animesh Kumar Dubey
package sim

import (
	"context"
	"fmt"
	"math"
	"math/rand/v2"
	"sort"
	"strings"
	"time"

	crawler "tutorials/system-design/web-crawler"
)

// Workload is the modelled web and run, shared by every config.
type Workload struct {
	Hosts         int
	TotalPages    int
	HostZipfS     float64 // host size skew: host k has about 1/k^s of the pages
	LinksPerPage  int
	SameHostLinks float64 // share of links that stay on the host
	Duration      time.Duration
	SlotsPerNode  int // concurrent fetches per node
	BackQueues    int // hosts a node works on at once; 0 means 3 per slot
	// Politeness: MinDelay when robots.txt says nothing; some hosts ask
	// for more.
	MinDelay     time.Duration
	Delay2sShare float64 // hosts with Crawl-delay: 2
	Delay5sShare float64 // hosts with Crawl-delay: 5
	// Latency: per host median (lognormal), slow hosts, jitter, transfer.
	MedianLatency time.Duration
	SlowHostShare float64 // these hosts are 6 times slower
	Bandwidth     float64 // bytes per second per fetch
	DNSLatency    time.Duration
	// Failures.
	TimeoutRate      float64
	Error503Rate     float64
	FetchTimeout     time.Duration
	RateLimitedShare float64       // hosts with their own rate limit
	RateLimitGap     time.Duration // they answer 429 to requests closer than this
	RateLimitRetry   time.Duration // with this Retry-After
	TrapHostShare    float64       // hosts with an endless calendar
	TrapCap          int           // the trap guard's per-pattern cap
	// Content: median page size; change rates by host class.
	MedianPageBytes float64
	NewsShare       float64 // hosts whose pages change every NewsEvery on average
	BlogShare       float64
	NewsEvery       time.Duration
	BlogEvery       time.Duration
	StaticEvery     time.Duration
	Recrawl         crawler.RecrawlPolicy
	// Churn in the multi-node host-partitioned configs.
	JoinAt, CrashAt time.Duration
	DetectAfter     time.Duration
}

// DefaultWorkload is the workload behind make load-test and the golden file.
func DefaultWorkload() Workload {
	return Workload{
		Hosts: 1000, TotalPages: 60_000, HostZipfS: 1.0, LinksPerPage: 8, SameHostLinks: 0.8,
		Duration: 10 * time.Minute, SlotsPerNode: 16,
		MinDelay: time.Second, Delay2sShare: 0.2, Delay5sShare: 0.05,
		MedianLatency: 150 * time.Millisecond, SlowHostShare: 0.1, Bandwidth: 2_000_000, DNSLatency: 40 * time.Millisecond,
		TimeoutRate: 0.003, Error503Rate: 0.01, FetchTimeout: 10 * time.Second,
		RateLimitedShare: 0.05, RateLimitGap: 3 * time.Second, RateLimitRetry: 20 * time.Second,
		TrapHostShare: 0.05, TrapCap: 20,
		MedianPageBytes: 60_000, NewsShare: 0.1, BlogShare: 0.3,
		NewsEvery: 3 * time.Minute, BlogEvery: 30 * time.Minute, StaticEvery: 24 * time.Hour,
		Recrawl: crawler.RecrawlPolicy{Initial: 4 * time.Minute, Min: time.Minute, Max: time.Hour},
		JoinAt:  200 * time.Second, CrashAt: 400 * time.Second, DetectAfter: 5 * time.Second,
	}
}

// Config is one simulated cluster.
type Config struct {
	Name      string
	Nodes     int
	Partition crawler.PartitionMode
	Churn     bool // a node joins at JoinAt, one crashes at CrashAt
}

// Configs are the four clusters compared by make load-test.
func Configs() []Config {
	return []Config{
		{Name: "1 node", Nodes: 1, Partition: crawler.PartitionByHost},
		{Name: "4 nodes, join + crash", Nodes: 4, Partition: crawler.PartitionByHost, Churn: true},
		{Name: "16 nodes, join + crash", Nodes: 16, Partition: crawler.PartitionByHost, Churn: true},
		{Name: "16 nodes, URL hash", Nodes: 16, Partition: crawler.PartitionByURL},
	}
}

// OneNode is a single node with a different number of fetch slots or back
// queues: which of the two limits it?
type OneNode struct {
	Slots       int     `json:"slots"`
	BackQueues  int     `json:"back_queues"`
	PagesPerSec float64 `json:"pages_per_s"`
	BusySlots   float64 `json:"busy_slots"`
}

// OneNodeLimits runs one node with the default size, with 4 times the slots
// and with 10 times the back queues.
func OneNodeLimits() []OneNode {
	var out []OneNode
	for _, v := range [][2]int{{16, 48}, {64, 48}, {16, 480}} {
		w := DefaultWorkload()
		w.SlotsPerNode, w.BackQueues = v[0], v[1]
		r := Run(w, Configs()[0])
		out = append(out, OneNode{v[0], v[1], r.PagesPerSec, r.BusySlots})
	}
	return out
}

// Result is what one run measured.
type Result struct {
	Name        string  `json:"name"`
	Nodes       int     `json:"nodes"`
	Partition   string  `json:"partition"`
	Churn       bool    `json:"churn"`
	Requests    int     `json:"requests"`  // HTTP requests that reached a host
	Committed   int     `json:"committed"` // fetches the cluster recorded
	PagesPerSec float64 `json:"pages_per_s"`
	NewPages    int     `json:"new_pages"` // first fetches
	// SecondsToNew is when the run had fetched NewPagesGoal new pages (0:
	// never), the "how fast does the crawl cover the web" number.
	SecondsToNew     float64 `json:"seconds_to_20k_new_pages"`
	PeakPerSec       float64 `json:"peak_pages_per_s"` // busiest 10 s
	BusySlots        float64 `json:"busy_slots"`       // fetches in flight per live node, average over the run
	Revisits         int     `json:"revisits"`         // recrawls of a known page
	Errors           int     `json:"errors"`           // 429, 503, timeouts
	ErrorRatePct     float64 `json:"error_rate_pct"`
	Retries          int     `json:"retries"`
	GaveUp           int     `json:"gave_up"`
	Got429           int     `json:"got_429"`
	DuplicateFetches int     `json:"duplicate_fetches"` // a page committed twice for one discovery or revisit
	Requeued         int     `json:"requeued"`          // in-flight URLs of the crashed node, requested again
	Fenced           int     `json:"fenced"`
	LostURLs         int     `json:"lost_urls"` // accepted but neither done nor held by a live node
	// Politeness, as the hosts saw it.
	PolitenessViolations int     `json:"politeness_violations"` // two requests closer than the host's crawl delay
	HostMaxQPS           float64 `json:"host_max_qps"`          // busiest host, requests in its busiest 10 s / 10
	BusiestHostPages     int     `json:"busiest_host_pages"`
	BusiestHostDone      int     `json:"busiest_host_fetched"`
	// Latency of every request, DNS included.
	P50Ms float64 `json:"p50_ms"`
	P95Ms float64 `json:"p95_ms"`
	P99Ms float64 `json:"p99_ms"`
	// Bandwidth.
	BytesDownloaded int64   `json:"bytes_downloaded"`
	BytesSaved      int64   `json:"bytes_saved_by_conditional_get"`
	SavedPct        float64 `json:"saved_pct"`
	NotModified     int     `json:"not_modified"`
	// Everything else.
	DNSLookups     int     `json:"dns_lookups"`
	DNSResolved    int     `json:"dns_resolved"`
	Trapped        int     `json:"trapped"`
	LinksRemotePct float64 `json:"links_remote_pct"`
	HostsMoved     int     `json:"hosts_moved"`
	HostsRecovered int     `json:"hosts_recovered"`
	Accepted       int     `json:"accepted"`
	FrontierLeft   int     `json:"frontier_left"`
	BloomFalsePos  int     `json:"bloom_false_positives"`
	BloomBytes     int     `json:"bloom_bytes"`
	// Committed fetches per second in every 10 s of the run.
	PagesPerSecBy10s []float64 `json:"pages_per_s_by_10s"`
}

// NewPagesGoal is the coverage mark: seconds until this many new pages.
const NewPagesGoal = 20_000

// Start is the virtual time every run starts at.
var Start = time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)

// web is the synthetic web: everything about a host is drawn once from the
// seed; links are a pure function of the page, so every config crawls the
// same graph.
type web struct {
	w           Workload
	sizes       []int
	delay       []time.Duration // robots.txt Crawl-delay, 0 = none
	base        []time.Duration
	rateLimited []bool
	trap        []bool
	every       []time.Duration // mean time between changes of the host's pages
	popCDF      []float64       // which host a cross-host link points to
}

const seed = 2026

func newWeb(w Workload) *web {
	r := rand.New(rand.NewPCG(seed, 1))
	g := &web{w: w}
	weights := make([]float64, w.Hosts)
	total := 0.0
	for k := range weights {
		weights[k] = 1 / math.Pow(float64(k+1), w.HostZipfS)
		total += weights[k]
	}
	cum := 0.0
	for k := 0; k < w.Hosts; k++ {
		size := int(math.Round(float64(w.TotalPages) * weights[k] / total))
		g.sizes = append(g.sizes, max(size, 3))
		cum += weights[k] / total
		g.popCDF = append(g.popCDF, cum)
		d := time.Duration(0)
		switch x := r.Float64(); {
		case x < w.Delay5sShare:
			d = 5 * time.Second
		case x < w.Delay5sShare+w.Delay2sShare:
			d = 2 * time.Second
		}
		g.delay = append(g.delay, d)
		lat := time.Duration(float64(w.MedianLatency) * math.Exp(0.5*r.NormFloat64()))
		if r.Float64() < w.SlowHostShare {
			lat *= 6
		}
		g.base = append(g.base, lat)
		g.rateLimited = append(g.rateLimited, r.Float64() < w.RateLimitedShare)
		g.trap = append(g.trap, r.Float64() < w.TrapHostShare)
		switch x := r.Float64(); {
		case x < w.NewsShare:
			g.every = append(g.every, w.NewsEvery)
		case x < w.NewsShare+w.BlogShare:
			g.every = append(g.every, w.BlogEvery)
		default:
			g.every = append(g.every, w.StaticEvery)
		}
	}
	return g
}

func hostName(h int) string { return fmt.Sprintf("h%03d.test", h) }

func pageURL(h, i int) string { return fmt.Sprintf("http://%s/p%d", hostName(h), i) }

func hash(parts ...uint64) uint64 {
	x := uint64(seed)
	for _, p := range parts {
		x ^= p + 0x9e3779b97f4a7c15 + (x << 6) + (x >> 2)
		x = splitmix(x)
	}
	return x
}

func splitmix(x uint64) uint64 {
	x += 0x9e3779b97f4a7c15
	x = (x ^ (x >> 30)) * 0xbf58476d1ce4e5b9
	x = (x ^ (x >> 27)) * 0x94d049bb133111eb
	return x ^ (x >> 31)
}

func unit(x uint64) float64 { return float64(x>>11) / (1 << 53) }

// parse returns the host index and the page (or calendar month) of a URL.
func parse(u string) (h, i int, calendar bool) {
	rest := strings.TrimPrefix(u, "http://h")
	_, _ = fmt.Sscanf(rest, "%d", &h)
	if j := strings.Index(rest, "/calendar?month="); j >= 0 {
		_, _ = fmt.Sscanf(rest[j+len("/calendar?month="):], "%d", &i)
		return h, i, true
	}
	if j := strings.Index(rest, "/p"); j >= 0 {
		_, _ = fmt.Sscanf(rest[j+2:], "%d", &i)
	}
	return h, i, false
}

// links of a page: mostly to pages of the same host (biased to low
// numbers, like menus and indexes), the rest to popular hosts' front pages.
func (g *web) links(u string) []string {
	h, i, cal := parse(u)
	if cal {
		return []string{fmt.Sprintf("http://%s/calendar?month=%d", hostName(h), i+1), pageURL(h, 0)}
	}
	out := make([]string, 0, g.w.LinksPerPage+1)
	for k := 0; k < g.w.LinksPerPage; k++ {
		x := hash(uint64(h), uint64(i), uint64(k))
		if unit(x) < g.w.SameHostLinks {
			// Link to the next pages often (so the whole host is reachable)
			// and to a random page otherwise.
			var j int
			if k < 2 {
				j = i + 1 + k
			} else {
				j = int(unit(splitmix(x)) * float64(g.sizes[h]))
			}
			if j < g.sizes[h] {
				out = append(out, pageURL(h, j))
			}
			continue
		}
		t := sort.SearchFloat64s(g.popCDF, unit(splitmix(x)))
		if t >= g.w.Hosts {
			t = g.w.Hosts - 1
		}
		out = append(out, pageURL(t, int(unit(splitmix(x^1))*float64(min(5, g.sizes[t])))))
	}
	if i == 0 && g.trap[h] {
		out = append(out, fmt.Sprintf("http://%s/calendar?month=1", hostName(h)))
	}
	return out
}

// pageBytes is the page's size: lognormal around MedianPageBytes.
func (g *web) pageBytes(u string) int64 {
	h, i, cal := parse(u)
	c := uint64(0)
	if cal {
		c = 1
	}
	x := hash(0xb17e5, uint64(h), uint64(i), c)
	n := math.Sqrt(-2*math.Log(unit(x)+1e-12)) * math.Cos(2*math.Pi*unit(splitmix(x)))
	return int64(g.w.MedianPageBytes * math.Exp(0.7*n))
}

// pageState is what the simulation knows about one page across visits.
type pageState struct {
	lastFetch time.Time
	history   crawler.PageHistory
	scheduled int // discoveries + revisits issued
	committed int
}

type inflight struct {
	lease crawler.Lease
	start time.Time
	out   crawler.Outcome
	done  time.Time
	bytes int64
	saved int64
	is304 bool
	first bool
}

type runner struct {
	w        Workload
	g        *web
	cfg      Config
	c        *crawler.Cluster
	clock    *crawler.FakeClock
	r        *rand.Rand
	dns      map[string]*crawler.DNSCache
	crashed  map[string]bool
	flights  []inflight
	pages    map[string]*pageState
	recrawl  crawler.RecrawlQueue
	hostReqs [][]time.Time // per host, request start times
	lastReq  []time.Time   // per host, for the rate-limited hosts
	samples  []float64
	res      Result
	perTen   []int
	busySum  float64 // fetches in flight per live node, summed over the ticks
	ticks    int
}

// Run simulates one config.
func Run(w Workload, cfg Config) Result {
	rn := newRunner(w, cfg)
	rn.loop()
	return rn.finish()
}

func newRunner(w Workload, cfg Config) *runner {
	g := newWeb(w)
	rn := &runner{w: w, g: g, cfg: cfg, clock: crawler.NewFakeClock(Start), r: rand.New(rand.NewPCG(seed, 7)),
		dns: map[string]*crawler.DNSCache{}, crashed: map[string]bool{}, pages: map[string]*pageState{},
		hostReqs: make([][]time.Time, w.Hosts), lastReq: make([]time.Time, w.Hosts),
		perTen: make([]int, int(w.Duration/(10*time.Second))+1)}
	var names []string
	for i := 1; i <= cfg.Nodes; i++ {
		names = append(names, fmt.Sprintf("n%02d", i))
	}
	backQueues := w.BackQueues
	if backQueues <= 0 {
		backQueues = 3 * w.SlotsPerNode
	}
	rn.c = crawler.NewCluster(crawler.ClusterConfig{
		Nodes: names, Partition: cfg.Partition, ExpectedURLs: 200_000, BloomBits: 10,
		Frontier:     crawler.MercatorConfig{Priorities: 3, BackQueues: backQueues},
		Politeness:   crawler.PolitenessConfig{MinDelay: w.MinDelay},
		Traps:        &crawler.TrapConfig{MaxPerPattern: w.TrapCap},
		FetchTimeout: w.FetchTimeout, Seed: seed,
		Priority: func(it crawler.Item) int { // new pages: shallow ones first
			if it.Depth <= 2 {
				return 1
			}
			return 2
		},
		RobotsDelay: func(host string) (time.Duration, bool) {
			h, _, _ := parse("http://" + host + "/")
			return g.delay[h], g.delay[h] > 0
		},
	}, Start)
	for _, n := range names {
		rn.dns[n] = crawler.NewDNSCache(resolver{}, rn.clock)
	}
	var seeds []string
	for h := 0; h < 20; h++ {
		seeds = append(seeds, pageURL(h, 0))
	}
	for _, s := range seeds {
		rn.page(s).scheduled++
	}
	rn.c.Seed(seeds, Start)
	return rn
}

// resolver answers every name at once; the simulation adds DNSLatency to a
// fetch whose lookup missed the node's DNS cache.
type resolver struct{}

func (resolver) LookupHost(context.Context, string) ([]string, error) {
	return []string{"10.0.0.1"}, nil
}

func (rn *runner) page(u string) *pageState {
	p := rn.pages[u]
	if p == nil {
		p = &pageState{}
		rn.pages[u] = p
	}
	return p
}

func (rn *runner) loop() {
	const tick = 50 * time.Millisecond
	end := Start.Add(rn.w.Duration)
	joined, crashed, removed := false, false, false
	crashNode := "n02"
	for now := Start; now.Before(end); now = now.Add(tick) {
		rn.clock.Advance(now.Sub(rn.clock.Now()))
		rn.deliver(now)
		if rn.cfg.Churn {
			el := now.Sub(Start)
			if !joined && el >= rn.w.JoinAt {
				joined = true
				name := fmt.Sprintf("n%02d", rn.cfg.Nodes+1)
				if err := rn.c.Join(name, now); err != nil {
					panic(err)
				}
				rn.dns[name] = crawler.NewDNSCache(resolver{}, rn.clock)
			}
			if !crashed && el >= rn.w.CrashAt {
				crashed = true
				rn.c.Crash(crashNode)
				rn.crashed[crashNode] = true
			}
			if crashed && !removed && el >= rn.w.CrashAt+rn.w.DetectAfter {
				removed = true
				if err := rn.c.RemoveNode(crashNode, now); err != nil {
					panic(err)
				}
			}
		}
		if now.Sub(Start)%time.Second == 0 {
			for _, n := range rn.c.Members() {
				rn.c.Heartbeat(n, now)
			}
			rn.revisits(now)
		}
		rn.lease(now)
		live := 0
		for _, f := range rn.flights {
			if !rn.crashed[f.lease.Node] {
				live++
			}
		}
		rn.busySum += float64(live) / float64(len(rn.c.Members()))
		rn.ticks++
	}
}

// revisits moves due recrawls into the cluster.
func (rn *runner) revisits(now time.Time) {
	var later []string
	for {
		u, _, ok := rn.recrawl.PopDue(now)
		if !ok {
			break
		}
		p := rn.pages[u]
		prio := 2
		if iv := rn.w.Recrawl.Interval(&p.history); iv <= 5*time.Minute {
			prio = 0 // pages that change often jump the queue
		}
		if rn.c.Revisit(u, prio, now) {
			p.scheduled++
		} else {
			later = append(later, u) // owner down or still queued: try again in a minute
		}
	}
	for _, u := range later {
		rn.recrawl.Schedule(u, now.Add(time.Minute))
	}
}

func (rn *runner) lease(now time.Time) {
	busy := map[string]int{}
	for _, f := range rn.flights {
		busy[f.lease.Node]++
	}
	for _, n := range rn.c.NodeNames() {
		if rn.crashed[n] {
			continue
		}
		for busy[n] < rn.w.SlotsPerNode {
			l, ok := rn.c.Next(n, now)
			if !ok {
				break
			}
			busy[n]++
			rn.flights = append(rn.flights, rn.fetch(n, l, now))
		}
	}
}

// fetch models one HTTP request to the synthetic web.
func (rn *runner) fetch(node string, l crawler.Lease, now time.Time) inflight {
	u := l.Item.URL
	h, _, cal := parse(u)
	rn.hostReqs[h] = append(rn.hostReqs[h], now)
	rn.res.Requests++
	lat := time.Duration(float64(rn.g.base[h]) * (0.5 + rn.r.ExpFloat64()*0.5))
	before := rn.dns[node].Stats().Resolved
	_, _ = rn.dns[node].Lookup(context.Background(), l.Item.Host)
	if rn.dns[node].Stats().Resolved > before {
		lat += rn.w.DNSLatency
	}
	f := inflight{lease: l, start: now}
	limited := rn.g.rateLimited[h] && !rn.lastReq[h].IsZero() && now.Sub(rn.lastReq[h]) < rn.w.RateLimitGap
	rn.lastReq[h] = now
	switch x := rn.r.Float64(); {
	case x < rn.w.TimeoutRate:
		f.out = crawler.Outcome{Status: 0, Latency: rn.w.FetchTimeout}
	case limited:
		f.out = crawler.Outcome{Status: 429, Latency: lat, RetryAfter: rn.w.RateLimitRetry}
		rn.res.Got429++
	case x < rn.w.TimeoutRate+rn.w.Error503Rate:
		f.out = crawler.Outcome{Status: 503, Latency: lat}
	default:
		p := rn.page(u)
		size := rn.g.pageBytes(u)
		changed := true
		if !p.lastFetch.IsZero() && !cal {
			lambda := 1 / rn.g.every[h].Seconds()
			changed = rn.r.Float64() < 1-math.Exp(-lambda*now.Sub(p.lastFetch).Seconds())
		}
		f.first = p.lastFetch.IsZero()
		if changed {
			lat += time.Duration(float64(size) / rn.w.Bandwidth * float64(time.Second))
			f.bytes = size + crawler.HeaderBytes
			f.out = crawler.Outcome{Status: 200, Latency: lat, Links: rn.g.links(u)}
		} else {
			f.bytes, f.saved, f.is304 = crawler.HeaderBytes, size, true
			f.out = crawler.Outcome{Status: 304, Latency: lat}
		}
	}
	f.done = now.Add(f.out.Latency)
	rn.samples = append(rn.samples, float64(f.out.Latency.Microseconds())/1000)
	return f
}

// deliver completes every fetch that has finished by now, in time order.
func (rn *runner) deliver(now time.Time) {
	sort.SliceStable(rn.flights, func(i, j int) bool { return rn.flights[i].done.Before(rn.flights[j].done) })
	keep := rn.flights[:0]
	var due []inflight
	for _, f := range rn.flights {
		if f.done.After(now) {
			keep = append(keep, f)
		} else {
			due = append(due, f)
		}
	}
	rn.flights = keep
	for _, f := range due {
		if rn.crashed[f.lease.Node] {
			continue // lost with the node
		}
		st := f.out.Status
		if crawler.Overloaded(st) {
			rn.res.Errors++
		}
		if err := rn.c.Complete(f.lease, f.out, f.done); err != nil {
			continue // fenced
		}
		if crawler.Overloaded(st) {
			continue
		}
		u := f.lease.Item.URL
		p := rn.page(u)
		// Only now does the crawler have the page. An answer that died with
		// its node was never stored, so the URL still counts as new.
		p.lastFetch = f.start
		p.committed++
		if p.committed > max(p.scheduled, 1) {
			rn.res.DuplicateFetches++
		}
		rn.res.Committed++
		if f.first {
			rn.res.NewPages++
			if rn.res.NewPages == NewPagesGoal {
				rn.res.SecondsToNew = round(f.done.Sub(Start).Seconds(), 1)
			}
		} else {
			rn.res.Revisits++
		}
		if bucket := int(f.done.Sub(Start) / (10 * time.Second)); bucket < len(rn.perTen) {
			rn.perTen[bucket]++
		}
		rn.res.BytesDownloaded += f.bytes
		rn.res.BytesSaved += f.saved
		if f.is304 {
			rn.res.NotModified++
		}
		if _, _, cal := parse(u); !cal {
			p.history.Observe(f.done, st == 200 && !f.first)
			rn.recrawl.Schedule(u, f.done.Add(rn.w.Recrawl.Interval(&p.history)))
		}
		for _, link := range f.out.Links {
			// Count discoveries the cluster will accept, for the
			// duplicate check: a URL's first sighting.
			if q := rn.pages[link]; q == nil {
				rn.page(link).scheduled = 1
			}
		}
	}
}

func (rn *runner) finish() Result {
	r := &rn.res
	w := rn.w
	r.Name, r.Nodes, r.Partition, r.Churn = rn.cfg.Name, rn.cfg.Nodes, string(rn.cfg.Partition), rn.cfg.Churn
	st := rn.c.Stats()
	r.Retries, r.GaveUp, r.Requeued, r.Fenced, r.Trapped = st.Retries, st.GaveUp, st.Requeued, st.Fenced, st.Trapped
	r.HostsMoved, r.HostsRecovered, r.Accepted = st.HostsMoved, st.HostsRecovered, st.Accepted
	if total := st.LinksLocal + st.LinksRemote; total > 0 {
		r.LinksRemotePct = round(100*float64(st.LinksRemote)/float64(total), 1)
	}
	r.BusySlots = round(rn.busySum/float64(rn.ticks), 1)
	r.PagesPerSec = round(float64(r.Committed)/w.Duration.Seconds(), 1)
	if r.Requests > 0 {
		r.ErrorRatePct = round(100*float64(r.Errors)/float64(r.Requests), 2)
	}
	r.P50Ms = round(crawler.Percentile(rn.samples, 50), 1)
	r.P95Ms = round(crawler.Percentile(rn.samples, 95), 1)
	r.P99Ms = round(crawler.Percentile(rn.samples, 99), 1)
	if r.BytesDownloaded+r.BytesSaved > 0 {
		r.SavedPct = round(100*float64(r.BytesSaved)/float64(r.BytesDownloaded+r.BytesSaved), 1)
	}
	// In-flight fetches when the run stops are still held, not lost.
	pending, held := rn.c.Audit()
	r.LostURLs = pending - held
	for _, n := range rn.c.NodeNames() {
		s, _ := rn.c.Node(n)
		if s.Alive && !s.Crashed {
			r.FrontierLeft += s.Queued
		}
		r.BloomFalsePos += s.Seen.FalsePositives
		r.BloomBytes += s.BloomBytes
		if d := rn.dns[n]; d != nil {
			ds := d.Stats()
			r.DNSLookups += ds.Lookups
			r.DNSResolved += ds.Resolved
		}
	}
	// Politeness as the hosts saw it.
	for h, reqs := range rn.hostReqs {
		delay := rn.g.delay[h]
		if delay == 0 {
			delay = w.MinDelay
		}
		lo := 0
		for i := range reqs {
			if i > 0 && reqs[i].Sub(reqs[i-1]) < delay {
				r.PolitenessViolations++
			}
			for reqs[i].Sub(reqs[lo]) >= 10*time.Second {
				lo++
			}
			if q := float64(i-lo+1) / 10; q > r.HostMaxQPS {
				r.HostMaxQPS = q
			}
		}
	}
	r.BusiestHostPages = rn.g.sizes[0]
	for i := 0; i < rn.g.sizes[0]; i++ {
		if p := rn.pages[pageURL(0, i)]; p != nil && p.committed > 0 {
			r.BusiestHostDone++
		}
	}
	for _, n := range rn.perTen[:len(rn.perTen)-1] {
		r.PagesPerSecBy10s = append(r.PagesPerSecBy10s, round(float64(n)/10, 1))
		r.PeakPerSec = max(r.PeakPerSec, round(float64(n)/10, 1))
	}
	return *r
}

func round(x float64, digits int) float64 {
	p := math.Pow(10, float64(digits))
	return math.Round(x*p) / p
}

// RunAll runs every config of Configs on DefaultWorkload.
func RunAll() []Result {
	var out []Result
	for _, c := range Configs() {
		out = append(out, Run(DefaultWorkload(), c))
	}
	return out
}

// Table formats results for the terminal.
func Table(rs []Result) string {
	var b strings.Builder
	fmt.Fprintf(&b, "%-23s %8s %7s %6s %7s %6s %4s %4s %8s %7s %6s %6s %6s %7s %6s\n",
		"config", "requests", "pages/s", "peak", "20k new", "err %", "dup", "lost", "too soon", "hostQPS",
		"p50 ms", "p95 ms", "p99 ms", "saved %", "remote")
	for _, r := range rs {
		to := "never"
		if r.SecondsToNew > 0 {
			to = fmt.Sprintf("%.0f s", r.SecondsToNew)
		}
		fmt.Fprintf(&b, "%-23s %8d %7.1f %6.1f %7s %6.2f %4d %4d %8d %7.1f %6.0f %6.0f %6.0f %7.1f %5.1f%%\n",
			r.Name, r.Requests, r.PagesPerSec, r.PeakPerSec, to, r.ErrorRatePct, r.DuplicateFetches, r.LostURLs,
			r.PolitenessViolations, r.HostMaxQPS, r.P50Ms, r.P95Ms, r.P99Ms, r.SavedPct, r.LinksRemotePct)
	}
	return b.String()
}

// WorkloadSummary is the workload as written to the golden file.
func WorkloadSummary(w Workload) map[string]any {
	g := newWeb(w)
	pages := 0
	for _, n := range g.sizes {
		pages += n
	}
	return map[string]any{
		"hosts": w.Hosts, "pages": pages, "busiest_host_pages": g.sizes[0], "median_host_pages": g.sizes[w.Hosts/2],
		"duration_s": int(w.Duration.Seconds()), "slots_per_node": w.SlotsPerNode, "back_queues_per_node": 3 * w.SlotsPerNode,
		"links_per_page": w.LinksPerPage, "same_host_links_pct": int(100 * w.SameHostLinks),
		"min_delay_ms": w.MinDelay.Milliseconds(), "delay_2s_pct": int(100 * w.Delay2sShare), "delay_5s_pct": int(100 * w.Delay5sShare),
		"median_latency_ms": w.MedianLatency.Milliseconds(), "dns_latency_ms": w.DNSLatency.Milliseconds(),
		"timeout_pct": 100 * w.TimeoutRate, "error_503_pct": 100 * w.Error503Rate,
		"rate_limited_hosts_pct": int(100 * w.RateLimitedShare), "rate_limit_gap_ms": w.RateLimitGap.Milliseconds(),
		"retry_after_s": int(w.RateLimitRetry.Seconds()), "trap_hosts_pct": int(100 * w.TrapHostShare), "trap_cap": w.TrapCap,
		"median_page_bytes": int(w.MedianPageBytes), "news_every_s": int(w.NewsEvery.Seconds()),
		"blog_every_s": int(w.BlogEvery.Seconds()), "static_every_s": int(w.StaticEvery.Seconds()),
		"recrawl_initial_s": int(w.Recrawl.Initial.Seconds()), "recrawl_min_s": int(w.Recrawl.Min.Seconds()),
		"join_at_s": int(w.JoinAt.Seconds()), "crash_at_s": int(w.CrashAt.Seconds()), "detect_after_s": int(w.DetectAfter.Seconds()),
		"new_pages_goal": NewPagesGoal,
	}
}
