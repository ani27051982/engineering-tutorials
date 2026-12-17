// Package sim is a deterministic simulation of the cache cluster on a
// virtual clock, the first half of make load-test.
//
// It drives the real code of this lesson: memory-bounded nodes with slab
// classes, the coordinator and its cluster maps, the gossip failure
// detector, server-side replication (sync or async), the cluster client and
// its map refreshes, and the metrics module's percentiles. What it models
// instead of measuring is time: each network hop, each database call and
// each timeout adds a modelled latency to the request, and the database
// rejects work above its capacity. Nothing sleeps, so 40 simulated seconds
// of 4,200 requests per second run in well under a second and give the
// same numbers on every run (the golden file depends on that).
//
// The story of every run: a warm cache serves Zipf-distributed reads; at
// 10 s node n2 crashes; the failure detector declares it dead and the
// coordinator removes it (promoting its replicas); at 25 s a fifth node
// joins, cold or warmed; the run ends at 40 s.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"errors"
	"fmt"
	"math"
	"math/rand/v2"
	"strings"
	"time"

	dcache "tutorials/system-design/distributed-cache"
)

// Workload is the modelled traffic and environment, shared by every config.
type Workload struct {
	Keys       int
	ZipfS      float64
	ReadRate   float64 // reads per second
	WriteRate  float64 // database updates per second (each invalidates the cache)
	Duration   time.Duration
	WarmUp     time.Duration // run before t = 0, not measured
	CrashAt    time.Duration
	CrashNode  string
	JoinAt     time.Duration
	JoinNode   string
	TTL        time.Duration
	NodeMemory int64
	PageBytes  int64
	// Network and database model.
	RTT          time.Duration // one cache round trip (plus exponential jitter of RTT/3)
	Timeout      time.Duration // what a call to a crashed node costs before it fails
	DBLatency    time.Duration // one database call when the database is idle
	DBCapacity   float64       // database calls per second it can take; more are rejected
	GossipEvery  time.Duration
	SuspectAfter time.Duration
	DeadAfter    time.Duration
	Lease        time.Duration
	RefreshEvery time.Duration // client map refresh
	FlushEvery   time.Duration // async replication flush
}

// DefaultWorkload is the workload behind make load-test and the golden file.
func DefaultWorkload() Workload {
	return Workload{
		Keys: 20_000, ZipfS: 1.1, ReadRate: 4000, WriteRate: 100,
		Duration: 40 * time.Second, WarmUp: 15 * time.Second,
		CrashAt: 10*time.Second + 50*time.Millisecond, CrashNode: "n2", JoinAt: 25 * time.Second, JoinNode: "n5",
		TTL: time.Minute, NodeMemory: 4 << 20, PageBytes: 64 << 10,
		RTT: 300 * time.Microsecond, Timeout: 50 * time.Millisecond,
		DBLatency: 4 * time.Millisecond, DBCapacity: 1200,
		GossipEvery: 200 * time.Millisecond, SuspectAfter: time.Second, DeadAfter: 2 * time.Second,
		Lease: 1500 * time.Millisecond, RefreshEvery: 500 * time.Millisecond, FlushEvery: 100 * time.Millisecond,
	}
}

// Config is one simulated cluster.
type Config struct {
	Name        string                 `json:"name"`
	Replication int                    `json:"replication"`
	Mode        dcache.ReplicationMode `json:"-"`
	WarmJoin    bool                   `json:"warm_join"`
	Seed        uint64                 `json:"-"`
}

// Configs are the four clusters compared by make load-test.
func Configs() []Config {
	return []Config{
		{Name: "RF 1, cold join", Replication: 1, Mode: dcache.Async, Seed: 7},
		{Name: "RF 2 async, cold join", Replication: 2, Mode: dcache.Async, Seed: 7},
		{Name: "RF 2 sync, cold join", Replication: 2, Mode: dcache.Sync, Seed: 7},
		{Name: "RF 2 async, warm join", Replication: 2, Mode: dcache.Async, WarmJoin: true, Seed: 7},
	}
}

// Phase summarises one stretch of the run.
type Phase struct {
	Name        string  `json:"name"`
	FromS       int     `json:"from_s"`
	ToS         int     `json:"to_s"`
	HitRatioPct float64 `json:"hit_ratio_pct"`
	DBPeakQPS   int     `json:"db_peak_qps"`
	Errors      int     `json:"errors"`
}

// Result is what one run measured (from t = 0, the warm-up excluded).
type Result struct {
	Name          string  `json:"name"`
	Replication   int     `json:"replication"`
	Mode          string  `json:"mode"`
	WarmJoin      bool    `json:"warm_join"`
	Requests      int     `json:"requests"`
	Reads         int     `json:"reads"`
	Writes        int     `json:"writes"`
	ThroughputRPS float64 `json:"throughput_rps"`
	HitRatioPct   float64 `json:"hit_ratio_pct"`
	DBQueries     int     `json:"db_queries"`
	DBAvgQPS      float64 `json:"db_avg_qps"`
	DBPeakQPS     int     `json:"db_peak_qps"`
	Errors        int     `json:"errors"`
	ErrorRatePct  float64 `json:"error_rate_pct"`
	StaleReads    int     `json:"stale_reads"`
	P50Ms         float64 `json:"p50_ms"`
	P95Ms         float64 `json:"p95_ms"`
	P99Ms         float64 `json:"p99_ms"`
	WriteP99Ms    float64 `json:"write_p99_ms"`
	// The cache part of a write alone: the invalidation through the
	// primary (and, with sync, its replica).
	InvalidateP50Ms float64 `json:"invalidate_p50_ms"`
	InvalidateP99Ms float64 `json:"invalidate_p99_ms"`
	Failovers       int     `json:"failovers"`
	DeclaredDeadMs  int64   `json:"declared_dead_after_crash_ms"`
	HandedOff       int     `json:"handed_off_on_join"`
	Evictions       int     `json:"evictions"`
	Phases          []Phase `json:"phases"`
	// Per second of the run: database queries and failed requests.
	DBQPSBySecond  []int     `json:"db_qps_by_second"`
	ErrorsBySecond []int     `json:"errors_by_second"`
	HitPctBySecond []float64 `json:"hit_pct_by_second"`
}

// ErrDBOverloaded is the database refusing work above its capacity.
var ErrDBOverloaded = errors.New("sim: database overloaded")

type world struct {
	wl      Workload
	cfg     Config
	clock   *dcache.FakeClock
	start   time.Time // t = 0
	rng     *rand.Rand
	zipf    *rand.Zipf
	keys    []string
	values  []string // a value per key, 100 to 400 bytes
	dbVer   []uint64
	crashed map[string]bool
	nodes   map[string]*dcache.Node
	gossip  *dcache.Gossip
	coord   *dcache.Coordinator
	client  *dcache.ClusterClient

	// The request being served: latency charged by every hop.
	inRequest bool
	cost      time.Duration

	// Database load, in 100 ms windows.
	dbWindow    int64
	dbCount     int
	dbPrevCount int

	// Measurements (t >= 0 only).
	measuring bool
	res       Result
	samples   []float64
	writeLat  []float64
	invLat    []float64
	hits      int
	secDB     []int
	secErr    []int
	secHits   []int
	secReads  []int
	deadAt    time.Duration
}

func (w *world) now() time.Duration { return w.clock.Now().Sub(w.start) }

func (w *world) charge(d time.Duration) {
	if w.inRequest {
		w.cost += d
	}
}

func (w *world) rtt() time.Duration {
	return w.wl.RTT + time.Duration(w.rng.ExpFloat64()*float64(w.wl.RTT)/3)
}

// simNode puts the network model between the client (or a peer) and a real
// node: a crashed node costs a timeout, a live one a round trip.
type simNode struct {
	w    *world
	name string
	n    *dcache.Node
}

func (s *simNode) hop() error {
	if s.w.crashed[s.name] {
		s.w.charge(s.w.wl.Timeout)
		return fmt.Errorf("%w: %s timed out", dcache.ErrNodeDown, s.name)
	}
	s.w.charge(s.w.rtt())
	return nil
}

func (s *simNode) Get(key string, ifVersion uint64) (dcache.GetResult, error) {
	if err := s.hop(); err != nil {
		return dcache.GetResult{}, err
	}
	return s.n.Get(key, ifVersion)
}

func (s *simNode) ClusterSet(key, value string, version uint64, ttl time.Duration, epoch uint64) error {
	if err := s.hop(); err != nil {
		return err
	}
	return s.n.ClusterSet(key, value, version, ttl, epoch)
}

func (s *simNode) ClusterDelete(key string, version uint64, epoch uint64) error {
	if err := s.hop(); err != nil {
		return err
	}
	return s.n.ClusterDelete(key, version, epoch)
}

func (s *simNode) Replicate(epoch uint64, ops []dcache.ReplOp) error {
	if err := s.hop(); err != nil {
		return err
	}
	return s.n.Replicate(epoch, ops)
}

// The control plane's calls cost no request any latency.
func (s *simNode) ApplyMap(m dcache.ClusterMap, lease time.Duration) error {
	if s.w.crashed[s.name] {
		return dcache.ErrNodeDown
	}
	return s.n.ApplyMap(m, lease)
}

func (s *simNode) HandOff(to string, next dcache.ClusterMap, limit int) (int, error) {
	if s.w.crashed[s.name] {
		return 0, dcache.ErrNodeDown
	}
	return s.n.HandOff(to, next, limit)
}

func (w *world) addNode(name string) {
	store := dcache.NewMemoryStore(dcache.MemoryConfig{MaxBytes: w.wl.NodeMemory, PageBytes: w.wl.PageBytes}, w.clock)
	n := dcache.NewNodeWithStore(name, store)
	peers := map[string]dcache.Replicator{}
	for other, node := range w.nodes {
		peers[other] = &simNode{w, other, node}
		node.AddPeer(name, &simNode{w, name, n})
	}
	n.ConfigureCluster(dcache.ClusterNodeConfig{Peers: peers})
	w.nodes[name] = n
	if w.client != nil {
		w.client.AddNode(name, &simNode{w, name, n})
	}
}

// dbCall charges one database call, or fails it when the current 100 ms
// window is already at capacity. Latency grows with the load of the
// previous window (queueing): DBLatency / (1 - 0.9 x utilisation).
func (w *world) dbCall() error {
	win := int64(w.now() / (100 * time.Millisecond))
	if win != w.dbWindow {
		if win == w.dbWindow+1 {
			w.dbPrevCount = w.dbCount
		} else {
			w.dbPrevCount = 0
		}
		w.dbWindow, w.dbCount = win, 0
	}
	capacity := int(w.wl.DBCapacity / 10)
	if w.dbCount >= capacity {
		w.charge(time.Millisecond) // "too many connections" comes back fast
		return ErrDBOverloaded
	}
	w.dbCount++
	if w.measuring {
		w.res.DBQueries++
		w.secDB[w.second()]++
	}
	util := math.Min(1, float64(w.dbPrevCount)/float64(capacity))
	w.charge(time.Duration(float64(w.wl.DBLatency) / (1 - 0.9*util)))
	return nil
}

func (w *world) second() int {
	s := int(w.now() / time.Second)
	return min(max(s, 0), len(w.secDB)-1)
}

func (w *world) value(k int) string {
	return w.values[k] + fmt.Sprintf("#%d", w.dbVer[k])
}

// read is cache-aside: cache, then on a miss (or no answer) the database
// and a fill stamped with the row version.
func (w *world) read() {
	k := int(w.zipf.Uint64())
	key := w.keys[k]
	res, err := w.client.GetEntry(key)
	if err == nil && res.Status == dcache.Hit {
		if w.measuring {
			w.hits++
			w.secHits[w.second()]++
			if res.Version < w.dbVer[k] {
				w.res.StaleReads++
			}
		}
		return
	}
	if dbErr := w.dbCall(); dbErr != nil {
		w.fail()
		return
	}
	if err == nil {
		_ = w.client.SetAt(key, w.value(k), w.dbVer[k], w.wl.TTL)
	}
}

// write updates the row and invalidates the cache at the new version.
func (w *world) write() {
	k := int(w.zipf.Uint64())
	if err := w.dbCall(); err != nil {
		w.fail()
		return
	}
	w.dbVer[k]++
	before := w.cost
	_ = w.client.DeleteAt(w.keys[k], w.dbVer[k])
	if w.measuring {
		w.invLat = append(w.invLat, float64(w.cost-before)/float64(time.Millisecond))
	}
}

func (w *world) fail() {
	if w.measuring {
		w.res.Errors++
		w.secErr[w.second()]++
	}
}

func (w *world) verdict(name string) dcache.MemberState { return w.gossip.Verdict(name, w.clock.Now()) }

// Run simulates one config.
func Run(wl Workload, cfg Config) Result {
	clk := dcache.NewFakeClock(time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC))
	r := rand.New(rand.NewPCG(cfg.Seed, 0xcac4e))
	w := &world{
		wl: wl, cfg: cfg, clock: clk, start: clk.Now().Add(wl.WarmUp), rng: r,
		zipf:    rand.NewZipf(rand.New(rand.NewPCG(cfg.Seed, 0x21bf)), wl.ZipfS, 1, uint64(wl.Keys-1)),
		crashed: map[string]bool{}, nodes: map[string]*dcache.Node{}, dbWindow: -1 << 40,
	}
	secs := int(wl.Duration / time.Second)
	w.secDB, w.secErr, w.secHits, w.secReads = make([]int, secs), make([]int, secs), make([]int, secs), make([]int, secs)
	vr := rand.New(rand.NewPCG(cfg.Seed, 0x5a1e))
	for i := 0; i < wl.Keys; i++ {
		w.keys = append(w.keys, fmt.Sprintf("user:%06d", i))
		w.values = append(w.values, strings.Repeat("x", 100+vr.IntN(300)))
		w.dbVer = append(w.dbVer, 1)
	}
	initial := []string{"n1", "n2", "n3", "n4"}
	members := map[string]dcache.Member{}
	for _, n := range initial {
		w.addNode(n)
	}
	for _, n := range initial {
		members[n] = &simNode{w, n, w.nodes[n]}
	}
	w.gossip = dcache.NewGossip(initial, dcache.GossipConfig{SuspectAfter: wl.SuspectAfter, DeadAfter: wl.DeadAfter, Seed: cfg.Seed}, clk.Now())
	w.coord = dcache.NewCoordinator(dcache.CoordinatorConfig{Replication: cfg.Replication, Mode: cfg.Mode, Lease: wl.Lease, Clock: clk}, members)
	w.coord.Publish()
	apis := map[string]dcache.ClusterNodeAPI{}
	for _, n := range initial {
		apis[n] = &simNode{w, n, w.nodes[n]}
	}
	client, err := dcache.NewClusterClient(dcache.ClusterClientConfig{
		MapSource: func() (dcache.ClusterMap, error) { return w.coord.Map(), nil },
		Nodes:     apis, RefreshEvery: wl.RefreshEvery, Clock: clk,
	})
	if err != nil {
		panic(err)
	}
	w.client = client

	// Periodic work, in virtual time from the start of the warm-up.
	nextGossip, nextFlush := wl.GossipEvery, wl.FlushEvery
	crashed, joined := false, false
	rate := wl.ReadRate + wl.WriteRate
	t := time.Duration(0) // since the start of the warm-up
	end := wl.WarmUp + wl.Duration
	for {
		t += time.Duration(r.ExpFloat64() * float64(time.Second) / rate)
		if t >= end {
			break
		}
		// Background work due before this arrival, in time order.
		for {
			next := min(nextGossip, nextFlush)
			if next > t {
				break
			}
			w.advanceTo(next)
			if next == nextFlush {
				for _, n := range sortedNames(w.nodes) {
					w.nodes[n].FlushReplication()
				}
				nextFlush += wl.FlushEvery
			}
			if next == nextGossip {
				w.gossip.Tick(clk.Now())
				before := w.coord.Map().Epoch
				w.coord.Tick(w.verdict)
				if w.coord.Map().Epoch != before && crashed && w.deadAt == 0 {
					w.deadAt = w.now() - wl.CrashAt
				}
				nextGossip += wl.GossipEvery
			}
		}
		w.advanceTo(t)
		w.measuring = w.now() >= 0
		if !crashed && w.now() >= wl.CrashAt {
			crashed = true
			w.crashed[wl.CrashNode] = true
			w.nodes[wl.CrashNode].SetDown(true)
			w.gossip.SetUp(wl.CrashNode, false)
		}
		if !joined && w.now() >= wl.JoinAt {
			joined = true
			w.addNode(wl.JoinNode)
			w.gossip.Add(wl.JoinNode, clk.Now())
			sent, _ := w.coord.Join(wl.JoinNode, &simNode{w, wl.JoinNode, w.nodes[wl.JoinNode]}, dcache.JoinOptions{Warm: cfg.WarmJoin})
			w.res.HandedOff = sent
		}
		w.inRequest, w.cost = true, 0
		isWrite := r.Float64() < wl.WriteRate/rate
		if isWrite {
			w.write()
		} else {
			if w.measuring {
				w.res.Reads++
				w.secReads[w.second()]++
			}
			w.read()
		}
		w.inRequest = false
		if w.measuring {
			ms := float64(w.cost) / float64(time.Millisecond)
			w.samples = append(w.samples, ms)
			if isWrite {
				w.res.Writes++
				w.writeLat = append(w.writeLat, ms)
			}
		}
	}
	return w.result()
}

func (w *world) advanceTo(sinceWarmUp time.Duration) {
	target := w.start.Add(sinceWarmUp - w.wl.WarmUp)
	if d := target.Sub(w.clock.Now()); d > 0 {
		w.clock.Advance(d)
	}
}

func sortedNames(m map[string]*dcache.Node) []string {
	out := make([]string, 0, len(m))
	for k := range m {
		out = append(out, k)
	}
	for i := 1; i < len(out); i++ {
		for j := i; j > 0 && out[j] < out[j-1]; j-- {
			out[j], out[j-1] = out[j-1], out[j]
		}
	}
	return out
}

func round(v float64, digits int) float64 {
	p := math.Pow(10, float64(digits))
	return math.Round(v*p) / p
}

func (w *world) result() Result {
	res := w.res
	res.Name, res.Replication, res.Mode, res.WarmJoin = w.cfg.Name, w.cfg.Replication, w.cfg.Mode.String(), w.cfg.WarmJoin
	res.Requests = res.Reads + res.Writes
	secs := w.wl.Duration.Seconds()
	res.ThroughputRPS = round(float64(res.Requests-res.Errors)/secs, 1)
	if res.Reads > 0 {
		res.HitRatioPct = round(100*float64(w.hits)/float64(res.Reads), 2)
	}
	if res.Requests > 0 {
		res.ErrorRatePct = round(100*float64(res.Errors)/float64(res.Requests), 3)
	}
	res.DBAvgQPS = round(float64(res.DBQueries)/secs, 1)
	for _, q := range w.secDB {
		res.DBPeakQPS = max(res.DBPeakQPS, q)
	}
	res.P50Ms = round(dcache.Percentile(w.samples, 50), 2)
	res.P95Ms = round(dcache.Percentile(w.samples, 95), 2)
	res.P99Ms = round(dcache.Percentile(w.samples, 99), 2)
	res.WriteP99Ms = round(dcache.Percentile(w.writeLat, 99), 2)
	res.InvalidateP50Ms = round(dcache.Percentile(w.invLat, 50), 2)
	res.InvalidateP99Ms = round(dcache.Percentile(w.invLat, 99), 2)
	res.Failovers = w.client.Stats().Failovers
	res.DeclaredDeadMs = w.deadAt.Milliseconds()
	for _, n := range sortedNames(w.nodes) {
		res.Evictions += w.nodes[n].Store().Stats().Evictions
	}
	res.DBQPSBySecond, res.ErrorsBySecond = w.secDB, w.secErr
	for i := range w.secReads {
		pct := 0.0
		if w.secReads[i] > 0 {
			pct = round(100*float64(w.secHits[i])/float64(w.secReads[i]), 1)
		}
		res.HitPctBySecond = append(res.HitPctBySecond, pct)
	}
	phase := func(name string, from, to time.Duration) Phase {
		p := Phase{Name: name, FromS: int(from / time.Second), ToS: int(to / time.Second)}
		hits, reads := 0, 0
		for s := p.FromS; s < p.ToS; s++ {
			hits += w.secHits[s]
			reads += w.secReads[s]
			p.DBPeakQPS = max(p.DBPeakQPS, w.secDB[s])
			p.Errors += w.secErr[s]
		}
		if reads > 0 {
			p.HitRatioPct = round(100*float64(hits)/float64(reads), 2)
		}
		return p
	}
	res.Phases = []Phase{
		phase("steady", 0, w.wl.CrashAt),
		phase("crash", w.wl.CrashAt, w.wl.JoinAt),
		phase("join", w.wl.JoinAt, w.wl.Duration),
	}
	return res
}

// RunAll runs every config of Configs on the default workload.
func RunAll() []Result {
	out := []Result{}
	for _, c := range Configs() {
		out = append(out, Run(DefaultWorkload(), c))
	}
	return out
}

// Table formats results as a plain-text table.
func Table(rs []Result) string {
	var b strings.Builder
	fmt.Fprintf(&b, "%-23s %6s %6s %8s %8s %8s %7s %6s %6s %6s %6s %8s %8s\n",
		"config", "hit %", "DB q/s", "DB peak", "join pk", "errors", "stale", "p50", "p95", "p99",
		"inv50", "inv p99", "dead ms")
	for _, r := range rs {
		fmt.Fprintf(&b, "%-23s %6.2f %6.0f %8d %8d %8d %7d %6.2f %6.2f %6.2f %6.2f %8.2f %8d\n",
			r.Name, r.HitRatioPct, r.DBAvgQPS, r.DBPeakQPS, r.Phases[2].DBPeakQPS, r.Errors, r.StaleReads,
			r.P50Ms, r.P95Ms, r.P99Ms, r.InvalidateP50Ms, r.InvalidateP99Ms, r.DeclaredDeadMs)
	}
	return b.String()
}
