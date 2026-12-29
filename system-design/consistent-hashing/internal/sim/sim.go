// Package sim is a deterministic discrete-event simulation of a cache or
// storage fleet placed by consistent hashing, on a virtual clock.
//
// It drives the real code of this lesson (Ring, BoundedLoad, Rendezvous,
// Jump, TopK and SaltedKey) with a modelled workload: Poisson arrivals,
// Zipf-distributed keys (a few very hot keys and a long tail), nodes with a
// fixed number of workers and exponential service times, a cache-miss
// penalty when a node serves a key it does not hold yet, a timeout, and
// nodes that join and crash during the run. Nothing sleeps and nothing
// touches the network, so 150,000 requests run in well under a second and
// give the same numbers on every run (the golden files depend on that).
//
// Each node is a FIFO queue in front of Workers servers: a request starts
// when a worker is free and is rejected (counted as an error) if it would
// wait longer than Timeout, the way a client gives up. A node that crashes
// fails everything it was serving and leaves the ring in the same instant.
// A real failure detector needs seconds for that, and until then every
// request for the dead node fails or has to go to a replica.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"container/heap"
	"fmt"
	"math"
	"math/rand/v2"
	"sort"
	"time"

	chash "tutorials/system-design/consistent-hashing"
)

// Event changes membership at a point of the run.
type Event struct {
	At   time.Duration
	Op   string // "add" or "crash"
	Node string
}

// Config is one simulated run.
type Config struct {
	Name string
	// Scheme places keys: "ring" (virtual nodes), "bounded" (ring with
	// bounded loads), "rendezvous" or "jump".
	Scheme string
	// HotKey is a hot-key mitigation on top of the ring: "" (none),
	// "salting" (hot keys found by a TopK are split into Salts copies) or
	// "replicas" (reads go to a random one of Replicas replicas).
	HotKey   string
	Nodes    []string
	Events   []Event
	Rate     float64       // arrivals per second (Poisson)
	Duration time.Duration // how long requests arrive
	Keys     int           // key universe
	ZipfS    float64       // Zipf exponent (> 1): larger means hotter top keys
	// WriteFraction of requests are writes. A write touches every copy:
	// all replicas, all salted copies of a hot key, or, under bounded load,
	// the copies that displaced reads left on other nodes, which it deletes.
	WriteFraction float64
	Workers       int           // per node
	MeanService   time.Duration // exponential
	MissPenalty   time.Duration // extra time when the node does not hold the key (cold cache, fetch from the database)
	Timeout       time.Duration // longest a request may wait in a queue
	VNodes        int
	Factor        float64 // bounded-load capacity factor
	Salts         int
	Replicas      int
	Seed          uint64
}

// Result is what one run measured.
type Result struct {
	Name         string  `json:"name"`
	Requests     int     `json:"requests"`
	Succeeded    int     `json:"succeeded"`
	Failed       int     `json:"failed"`
	ErrorRatePct float64 `json:"error_rate_pct"`
	GoodputRPS   float64 `json:"goodput_rps"`
	P50Ms        float64 `json:"p50_ms"`
	P95Ms        float64 `json:"p95_ms"`
	P99Ms        float64 `json:"p99_ms"`
	// MaxOverMean is the busiest node's offered work divided by the mean
	// over live nodes, averaged over 1-second windows; Peak is the worst
	// window. 1.0 is perfect balance.
	MaxOverMean     float64 `json:"max_over_mean"`
	PeakMaxOverMean float64 `json:"peak_max_over_mean"`
	// KeysMovedOnAdd and KeysMovedOnCrash count keys of the universe whose
	// owner changed at each membership event.
	KeysMovedOnAdd   int            `json:"keys_moved_on_add"`
	KeysMovedOnCrash int            `json:"keys_moved_on_crash"`
	CacheMisses      int            `json:"cache_misses"`
	Displaced        int            `json:"displaced"`
	HotKeysSalted    int            `json:"hot_keys_salted"`
	WorkPerRequest   float64        `json:"work_per_request"`
	WorkByNode       map[string]int `json:"work_by_node"`
	// UnreleasedLoad is the bounded-load work still counted once every
	// request is finished. Anything but 0 is a leak that raises the cap of
	// every node for good. It is a check on the simulation, not a result.
	UnreleasedLoad int `json:"-"`
	// PerSecondP99Ms and PerSecondMisses are the p99 latency of the
	// requests that arrived in each second, and the cache misses in it:
	// the timeline that shows what a membership change costs.
	PerSecondP99Ms  []float64 `json:"per_second_p99_ms"`
	PerSecondMisses []int     `json:"per_second_misses"`
}

// unit is one piece of work on one node.
type unit struct {
	node     string
	cacheKey string
	bounded  bool
	drop     bool // delete the node's copy instead of using it
}

// placer routes keys for one scheme.
type placer interface {
	owner(key string) string
	add(node string)
	remove(node string)
}

type ringPlacer struct{ r *chash.Ring }

func (p *ringPlacer) owner(k string) string { n, _ := p.r.Get(k); return n }
func (p *ringPlacer) add(n string)          { _ = p.r.Add(n) }
func (p *ringPlacer) remove(n string)       { p.r.Remove(n) }

type hrwPlacer struct{ r *chash.Rendezvous }

func (p *hrwPlacer) owner(k string) string { n, _ := p.r.Get(k); return n }
func (p *hrwPlacer) add(n string)          { _ = p.r.Add(n) }
func (p *hrwPlacer) remove(n string)       { p.r.Remove(n) }

// jumpPlacer keeps the bucket list: a new node is appended, a crashed node
// is cut out and the rest renumbered (jump hash cannot do anything else).
type jumpPlacer struct {
	nodes []string
	j     *chash.Jump
}

func newJumpPlacer(nodes []string) *jumpPlacer {
	p := &jumpPlacer{nodes: append([]string(nil), nodes...)}
	p.j = chash.NewJump(p.nodes...)
	return p
}

func (p *jumpPlacer) owner(k string) string { n, _ := p.j.Get(k); return n }
func (p *jumpPlacer) add(n string) {
	p.nodes = append(p.nodes, n)
	p.j = chash.NewJump(p.nodes...)
}
func (p *jumpPlacer) remove(n string) {
	out := make([]string, 0, len(p.nodes))
	for _, x := range p.nodes {
		if x != n {
			out = append(out, x)
		}
	}
	p.nodes = out
	p.j = chash.NewJump(p.nodes...)
}

// completion is a unit that finishes at a time.
type completion struct {
	at      time.Duration
	node    string
	req     int
	bounded bool
}

type completions []completion

func (h completions) Len() int { return len(h) }
func (h completions) Less(i, j int) bool {
	if h[i].at != h[j].at {
		return h[i].at < h[j].at
	}
	return h[i].req < h[j].req
}
func (h completions) Swap(i, j int) { h[i], h[j] = h[j], h[i] }
func (h *completions) Push(x any)   { *h = append(*h, x.(completion)) }
func (h *completions) Pop() any {
	old := *h
	x := old[len(old)-1]
	*h = old[:len(old)-1]
	return x
}

// arrival is one generated request.
type arrival struct {
	at      time.Duration
	key     string
	write   bool
	service time.Duration
}

// KeyName is the name of the key of Zipf rank i (0 is the hottest).
func KeyName(i int) string { return fmt.Sprintf("key-%06d", i) }

// workload generates the arrivals. It depends only on the workload fields
// and the seed, never on the scheme, so every configuration sees exactly
// the same requests.
func workload(cfg Config) []arrival {
	rng := rand.New(rand.NewPCG(cfg.Seed, cfg.Seed^0x9e3779b97f4a7c15))
	zipf := rand.NewZipf(rng, cfg.ZipfS, 1, uint64(cfg.Keys-1))
	var out []arrival
	t := time.Duration(0)
	for {
		t += time.Duration(rng.ExpFloat64() / cfg.Rate * float64(time.Second))
		if t >= cfg.Duration {
			return out
		}
		k := int(zipf.Uint64())
		w := rng.Float64() < cfg.WriteFraction
		s := time.Duration(rng.ExpFloat64() * float64(cfg.MeanService))
		out = append(out, arrival{at: t, key: KeyName(k), write: w, service: s})
	}
}

// Run simulates one configuration.
func Run(cfg Config) Result {
	res := Result{Name: cfg.Name, WorkByNode: map[string]int{}}
	route := rand.New(rand.NewPCG(cfg.Seed+1, 7)) // routing choices only

	var (
		ring    *chash.Ring
		bl      *chash.BoundedLoad
		pl      placer
		topk    *chash.TopK
		members = map[string]bool{}
	)
	for _, n := range cfg.Nodes {
		members[n] = true
	}
	switch cfg.Scheme {
	case "rendezvous":
		pl = &hrwPlacer{chash.NewRendezvous(cfg.Nodes...)}
	case "jump":
		pl = newJumpPlacer(cfg.Nodes)
	default:
		ring = chash.NewRing(cfg.VNodes, cfg.Nodes...)
		pl = &ringPlacer{ring}
		if cfg.Scheme == "bounded" {
			bl, _ = chash.NewBoundedLoad(ring, cfg.Factor)
		}
	}
	if cfg.HotKey == "salting" {
		topk = chash.NewTopK(64)
	}

	// Caches start warm: every node holds the keys it owns (and, with read
	// replicas, the keys it is a replica of).
	cache := map[string]map[string]bool{}
	for _, n := range cfg.Nodes {
		cache[n] = map[string]bool{}
	}
	for i := 0; i < cfg.Keys; i++ {
		k := KeyName(i)
		if cfg.HotKey == "replicas" {
			reps, _ := ring.Replicas(k, min(cfg.Replicas, ring.Len()))
			for _, r := range reps {
				cache[r][k] = true
			}
			continue
		}
		cache[pl.owner(k)][k] = true
	}

	workers := map[string][]time.Duration{}
	for _, n := range cfg.Nodes {
		workers[n] = make([]time.Duration, cfg.Workers)
	}
	arrivals := workload(cfg)
	latency := make([]time.Duration, len(arrivals))
	failed := make([]bool, len(arrivals))
	pending := &completions{}
	salted := map[string]bool{}

	type window struct {
		live   int
		work   map[string]int
		misses int
		lat    []float64
	}
	var windows []window

	moved := func(change func()) int {
		before := make([]string, cfg.Keys)
		for i := range before {
			before[i] = pl.owner(KeyName(i))
		}
		change()
		n := 0
		for i, b := range before {
			if pl.owner(KeyName(i)) != b {
				n++
			}
		}
		return n
	}

	nextEvent := 0
	units := make([]unit, 0, 8)
	for i, a := range arrivals {
		// 1. Finish everything that completed before this arrival.
		for pending.Len() > 0 && (*pending)[0].at <= a.at {
			c := heap.Pop(pending).(completion)
			if c.bounded {
				_ = bl.Release(c.node)
			}
		}
		// 2. Apply membership events that are due.
		for nextEvent < len(cfg.Events) && cfg.Events[nextEvent].At <= a.at {
			ev := cfg.Events[nextEvent]
			nextEvent++
			switch ev.Op {
			case "add":
				res.KeysMovedOnAdd += moved(func() { pl.add(ev.Node) })
				members[ev.Node] = true
				workers[ev.Node] = make([]time.Duration, cfg.Workers)
				cache[ev.Node] = map[string]bool{} // a new node starts cold
			case "crash":
				res.KeysMovedOnCrash += moved(func() { pl.remove(ev.Node) })
				delete(members, ev.Node)
				delete(workers, ev.Node)
				delete(cache, ev.Node)
				// Everything the node was serving fails.
				kept := (*pending)[:0]
				for _, c := range *pending {
					if c.node == ev.Node {
						failed[c.req] = true
						if c.bounded {
							_ = bl.Release(c.node)
						}
						continue
					}
					kept = append(kept, c)
				}
				*pending = kept
				heap.Init(pending)
			}
		}
		// 3. Route the request to one or more units of work.
		units = units[:0]
		key := a.key
		switch {
		case bl != nil:
			n, displaced, _ := bl.Acquire(key)
			if displaced {
				res.Displaced++
			}
			units = append(units, unit{node: n, cacheKey: key, bounded: true})
			if a.write {
				// Displaced reads left copies elsewhere, and this write
				// makes them stale: each is deleted, one piece of work on
				// its node (outside the cap, it cannot go anywhere else).
				for _, other := range sortedNames(members) {
					if other != n && cache[other][key] {
						units = append(units, unit{node: other, cacheKey: key, drop: true})
					}
				}
			}
		case cfg.HotKey == "replicas":
			reps, _ := ring.Replicas(key, min(cfg.Replicas, ring.Len()))
			if a.write {
				for _, r := range reps {
					units = append(units, unit{node: r, cacheKey: key})
				}
			} else {
				units = append(units, unit{node: reps[route.IntN(len(reps))], cacheKey: key})
			}
		case cfg.HotKey == "salting":
			topk.Observe(key)
			if topk.IsHot(key, 0.01, 1000) {
				salted[key] = true
				if a.write {
					for _, sk := range chash.SaltedKeys(key, cfg.Salts) {
						units = append(units, unit{node: pl.owner(sk), cacheKey: sk})
					}
				} else {
					sk := chash.SaltedKey(key, route.IntN(cfg.Salts))
					units = append(units, unit{node: pl.owner(sk), cacheKey: sk})
				}
			} else {
				units = append(units, unit{node: pl.owner(key), cacheKey: key})
			}
		default:
			units = append(units, unit{node: pl.owner(key), cacheKey: key})
		}

		// 4. Queue every unit on its node.
		w := int(a.at / time.Second)
		for len(windows) <= w {
			windows = append(windows, window{live: len(members), work: map[string]int{}})
		}
		var finish time.Duration
		for _, u := range units {
			windows[w].work[u.node]++
			res.WorkByNode[u.node]++
			ws := workers[u.node]
			best := 0
			for j := range ws {
				if ws[j] < ws[best] {
					best = j
				}
			}
			start := max(a.at, ws[best])
			if start-a.at > cfg.Timeout {
				failed[i] = true // the client gives up; no work is done
				if u.bounded {
					_ = bl.Release(u.node)
				}
				continue
			}
			svc := a.service
			switch {
			case u.drop:
				delete(cache[u.node], u.cacheKey)
			case !cache[u.node][u.cacheKey]:
				svc += cfg.MissPenalty
				cache[u.node][u.cacheKey] = true
				res.CacheMisses++
				windows[w].misses++
			}
			ws[best] = start + svc
			finish = max(finish, ws[best])
			heap.Push(pending, completion{at: ws[best], node: u.node, req: i, bounded: u.bounded})
		}
		latency[i] = finish - a.at
	}

	// Finish what is still running, so nothing may be left on the counters.
	for _, c := range *pending {
		if c.bounded {
			_ = bl.Release(c.node)
		}
	}
	if bl != nil {
		res.UnreleasedLoad = bl.InFlight()
	}

	// Collect.
	res.Requests = len(arrivals)
	samples := make([]float64, 0, len(arrivals))
	for i, a := range arrivals {
		if failed[i] {
			res.Failed++
			continue
		}
		res.Succeeded++
		ms := float64(latency[i]) / float64(time.Millisecond)
		samples = append(samples, ms)
		w := int(a.at / time.Second)
		windows[w].lat = append(windows[w].lat, ms)
	}
	for _, win := range windows {
		res.PerSecondP99Ms = append(res.PerSecondP99Ms, round(chash.Percentile(win.lat, 99), 1))
		res.PerSecondMisses = append(res.PerSecondMisses, win.misses)
	}
	work := 0
	for _, v := range res.WorkByNode {
		work += v
	}
	res.ErrorRatePct = round(100*float64(res.Failed)/float64(max(res.Requests, 1)), 2)
	res.GoodputRPS = round(float64(res.Succeeded)/cfg.Duration.Seconds(), 1)
	res.P50Ms = round(chash.Percentile(samples, 50), 1)
	res.P95Ms = round(chash.Percentile(samples, 95), 1)
	res.P99Ms = round(chash.Percentile(samples, 99), 1)
	res.WorkPerRequest = round(float64(work)/float64(max(res.Requests, 1)), 3)
	res.HotKeysSalted = len(salted)
	sum, peak := 0.0, 0.0
	for _, win := range windows {
		total, busiest := 0, 0
		for _, v := range win.work {
			total += v
			busiest = max(busiest, v)
		}
		if total == 0 || win.live == 0 {
			continue
		}
		r := float64(busiest) * float64(win.live) / float64(total)
		sum += r
		peak = max(peak, r)
	}
	res.MaxOverMean = round(sum/float64(max(len(windows), 1)), 2)
	res.PeakMaxOverMean = round(peak, 2)
	return res
}

func sortedNames(set map[string]bool) []string {
	out := make([]string, 0, len(set))
	for n := range set {
		out = append(out, n)
	}
	sort.Strings(out)
	return out
}

func round(v float64, places int) float64 {
	p := math.Pow(10, float64(places))
	return math.Round(v*p) / p
}

// RunAll runs every configuration in order.
func RunAll(cfgs []Config) []Result {
	out := make([]Result, len(cfgs))
	for i, c := range cfgs {
		out[i] = Run(c)
	}
	return out
}

// Base is the workload shared by every configuration: 5 nodes with 4
// workers and 2 ms mean service time (2,000 requests/s each, 10,000 in
// all), 5,500 requests/s for 30 s over 50,000 keys with Zipf exponent
// 1.1, a 10 ms miss penalty and a 250 ms timeout.
func Base() Config {
	return Config{
		Nodes:       []string{"a", "b", "c", "d", "e"},
		Rate:        5500,
		Duration:    30 * time.Second,
		Keys:        50000,
		ZipfS:       1.1,
		Workers:     4,
		MeanService: 2 * time.Millisecond,
		MissPenalty: 10 * time.Millisecond,
		Timeout:     250 * time.Millisecond,
		VNodes:      160,
		Factor:      1.25,
		Salts:       8,
		Replicas:    3,
		Seed:        42,
	}
}

// MembershipEvents: f joins at 10 s, c crashes at 20 s.
func MembershipEvents() []Event {
	return []Event{{At: 10 * time.Second, Op: "add", Node: "f"}, {At: 20 * time.Second, Op: "crash", Node: "c"}}
}

// SchemeComparison is the first table of make load-test: the four schemes
// on the same workload, with a node joining and another crashing.
func SchemeComparison() []Config {
	var out []Config
	for _, s := range []struct{ name, scheme string }{
		{"ring, 160 vnodes", "ring"},
		{"ring + bounded load 1.25", "bounded"},
		{"rendezvous (HRW)", "rendezvous"},
		{"jump hash", "jump"},
	} {
		c := Base()
		c.Name, c.Scheme, c.Events = s.name, s.scheme, MembershipEvents()
		out = append(out, c)
	}
	return out
}

// HotKeyComparison is the second table: four answers to a hot key on the
// same ring, with 5% writes and no membership changes.
func HotKeyComparison() []Config {
	var out []Config
	for _, s := range []struct{ name, scheme, hot string }{
		{"ring, no mitigation", "ring", ""},
		{"bounded load 1.25", "bounded", ""},
		{"key salting (8 copies)", "ring", "salting"},
		{"read replicas (3)", "ring", "replicas"},
	} {
		c := Base()
		c.Name, c.Scheme, c.HotKey, c.WriteFraction = s.name, s.scheme, s.hot, 0.05
		out = append(out, c)
	}
	return out
}

// Table formats results for the terminal.
func Table(rs []Result, hot bool) string {
	s := fmt.Sprintf("%-26s %8s %7s %9s %7s %7s %7s %8s %6s", "config", "requests", "errors", "goodput/s", "p50 ms", "p95 ms", "p99 ms", "max/mean", "peak")
	if hot {
		s += fmt.Sprintf(" %8s %7s %9s\n", "work/req", "misses", "displaced")
	} else {
		s += fmt.Sprintf(" %10s %10s %7s\n", "moved:add", "moved:crash", "misses")
	}
	for _, r := range rs {
		s += fmt.Sprintf("%-26s %8d %6.2f%% %9.1f %7.1f %7.1f %7.1f %8.2f %6.2f", r.Name, r.Requests, r.ErrorRatePct,
			r.GoodputRPS, r.P50Ms, r.P95Ms, r.P99Ms, r.MaxOverMean, r.PeakMaxOverMean)
		if hot {
			s += fmt.Sprintf(" %8.3f %7d %9d\n", r.WorkPerRequest, r.CacheMisses, r.Displaced)
		} else {
			s += fmt.Sprintf(" %10d %10d %7d\n", r.KeysMovedOnAdd, r.KeysMovedOnCrash, r.CacheMisses)
		}
	}
	return s
}

// Describe returns the shared workload as JSON-friendly values for the
// golden files.
func Describe(c Config) map[string]any {
	evs := make([]map[string]any, 0, len(c.Events))
	for _, e := range c.Events {
		evs = append(evs, map[string]any{"at_s": e.At.Seconds(), "op": e.Op, "node": e.Node})
	}
	nodes := append([]string(nil), c.Nodes...)
	sort.Strings(nodes)
	return map[string]any{
		"nodes": nodes, "events": evs, "rate_per_s": c.Rate, "duration_s": c.Duration.Seconds(),
		"keys": c.Keys, "zipf_s": c.ZipfS, "write_fraction": c.WriteFraction, "workers_per_node": c.Workers,
		"mean_service_ms": float64(c.MeanService) / float64(time.Millisecond),
		"miss_penalty_ms": float64(c.MissPenalty) / float64(time.Millisecond),
		"timeout_ms":      float64(c.Timeout) / float64(time.Millisecond),
		"vnodes":          c.VNodes, "bounded_factor": c.Factor, "salts": c.Salts, "replicas": c.Replicas, "seed": c.Seed,
	}
}

// DetectHotKeys feeds the keys of cfg's workload to a TopK with k counters
// and returns its top n next to the true counts: Space-Saving never
// undercounts, and Count - Error is a guaranteed lower bound.
func DetectHotKeys(cfg Config, k, n int) map[string]any {
	arrivals := workload(cfg)
	t := chash.NewTopK(k)
	truth := map[string]int{}
	for _, a := range arrivals {
		t.Observe(a.key)
		truth[a.key]++
	}
	rows := []map[string]any{}
	for _, e := range t.Top(n) {
		rows = append(rows, map[string]any{"key": e.Key, "estimate": e.Count, "error_bound": e.Error,
			"true_count": truth[e.Key], "share_pct": round(100*float64(truth[e.Key])/float64(len(arrivals)), 2)})
	}
	return map[string]any{"counters": k, "requests": len(arrivals), "distinct_keys_seen": len(truth), "top": rows}
}
