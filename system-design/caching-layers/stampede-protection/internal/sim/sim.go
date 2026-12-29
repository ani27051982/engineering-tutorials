// Package sim is a deterministic discrete-event simulation of a fleet of
// app instances reading hot keys through a shared cache in front of a
// database, on a virtual clock.
//
// It drives the real code of the lesson: every instance is a
// stampede.Instance with its own singleflight table, they share one
// stampede.Store and one stampede.LeaseService, and the engine's decisions
// (hit, stale, join, load, lease, retry) become events. The database is a
// queue with a fixed number of connections, so a stampede costs what it
// costs in production: queries wait, recomputes take longer, and more
// requests miss in the meantime. Nothing sleeps and nothing touches the
// network, so 520,000 requests run in about a second and give the same
// numbers on every run.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"container/heap"
	"fmt"
	"math"
	"math/rand/v2"
	"sort"
	"strings"
	"time"

	sp "tutorials/system-design/caching-layers/stampede-protection"
)

// Arrival is one scripted request (worked examples).
type Arrival struct {
	At       time.Duration
	Key      string
	Instance int
}

// Deploy models a planned cut-over to a new, empty cache cluster: the
// warm-up loads the hottest keys at a limited rate from At, and traffic
// moves from the old (warm) cluster to the new one between RampStart and
// RampStart + RampDuration.
type Deploy struct {
	At              time.Duration
	WarmRate        float64
	WarmConcurrency int
	RampStart       time.Duration
	RampDuration    time.Duration
}

// Config is one simulated run.
type Config struct {
	Name      string
	Mode      string // policy preset (stampede.Modes)
	Instances int
	Rate      float64 // requests per second over the fleet (Poisson)
	Keys      int     // number of hot keys
	ZipfS     float64 // key popularity: rank r has weight 1 / r^s
	TTL       time.Duration
	Duration  time.Duration
	// The database: every recompute takes Cost once it has a connection,
	// and there are DBConnections connections (queries beyond wait, FIFO).
	Cost          time.Duration
	DBConnections int
	StoreRTT      time.Duration // one cache round trip, added to every answer
	LockRTT       time.Duration // one lease-service round trip
	LockTimeout   time.Duration // give up on a lease call after this (0: wait)
	LeaseRetry    time.Duration
	Jitter        float64 // overrides the preset's jitter when >= 0
	RefreshTopK   int     // refresh-ahead of the K hottest keys (0: off)
	RefreshLead   time.Duration
	FlushAt       time.Duration // empty the cache at this time (0: never)
	Deploy        *Deploy
	NoSeed        bool // start with an empty cache
	Seed          uint64
	Arrivals      []Arrival // scripted requests instead of Poisson arrivals
	Record        bool      // keep a per-request trace (worked examples)
	SeriesStep    time.Duration
	PolicyChanges func(*sp.Policy)
}

// MainWorkload is the load test's fleet: 100 app instances, 20,000 req/s,
// 1,000 hot keys (Zipf, s = 1) all written at t = 0 with the same 10 s
// TTL, 200 ms per recompute, 500 database connections (2,500 recomputes/s
// at most), 26 s: both expiry waves are over in every mode without jitter,
// also where the refills of the first one came seconds late.
func MainWorkload(name, mode string) Config {
	return Config{Name: name, Mode: mode, Instances: 100, Rate: 20000, Keys: 1000, ZipfS: 1, TTL: 10 * time.Second,
		Duration: 26 * time.Second, Cost: 200 * time.Millisecond, DBConnections: 500, StoreRTT: time.Millisecond,
		LockRTT: time.Millisecond, LeaseRetry: 20 * time.Millisecond, Jitter: -1, RefreshLead: time.Second, Seed: 7,
		SeriesStep: 500 * time.Millisecond}
}

// Result is what one run measured.
type Result struct {
	Name      string `json:"name"`
	Mode      string `json:"mode"`
	Instances int    `json:"instances"`
	Requests  int    `json:"requests"`
	// How requests were answered.
	HitPct         float64 `json:"fresh_hit_pct"`
	StaleResponses int     `json:"stale_responses"`
	Waited         int     `json:"waited_for_recompute"` // joined a flight or polled for another instance's lease
	// Database load.
	DBQueries      int       `json:"db_queries"`
	PeakDBQPS      float64   `json:"peak_db_qps"` // busiest 100 ms, per second
	MaxDBQueue     int       `json:"max_db_queue"`
	DBQPSSeries    []float64 `json:"db_qps_series,omitempty"`
	SeriesStepS    float64   `json:"series_step_s,omitempty"`
	RecomputesPer  float64   `json:"recomputes_per_expiry"`
	MaxRecomputes  int       `json:"max_recomputes_one_expiry"`
	Refills        int       `json:"key_refills"`
	LockCalls      int       `json:"lock_calls"`
	FailOpen       int       `json:"fail_open_recomputes"`
	RejectedWrites int       `json:"rejected_writes"`
	// Latency of every request, ms.
	P50Ms float64 `json:"p50_ms"`
	P95Ms float64 `json:"p95_ms"`
	P99Ms float64 `json:"p99_ms"`
	MaxMs float64 `json:"max_ms"`
	// Flush and deploy runs: seconds after the event until every later
	// 100 ms slice answers at least 99% of requests from the cache.
	RecoverS float64 `json:"recover_s,omitempty"`
	// Worked examples only.
	Trace []TraceLine `json:"trace,omitempty"`
}

// TraceLine is one request of a recorded run.
type TraceLine struct {
	AtMs      float64 `json:"at_ms"`
	Instance  int     `json:"instance"`
	Source    string  `json:"source"`
	LatencyMs float64 `json:"latency_ms"`
}

type eventKind int

const (
	evArrival eventKind = iota
	evLeaseEval
	evLeaseReply
	evLeaseTimeout
	evRelease
	evRetry
	evDBDone
	evRefreshTick
	evFlush
	evWarmTick
)

type event struct {
	at    time.Duration
	seq   uint64
	kind  eventKind
	in    int
	f     *sp.Flight
	reply sp.LeaseReply
	key   string
	token uint64
	req   *request
}

type eventQueue []*event

func (q eventQueue) Len() int { return len(q) }
func (q eventQueue) Less(i, j int) bool {
	if q[i].at != q[j].at {
		return q[i].at < q[j].at
	}
	return q[i].seq < q[j].seq
}
func (q eventQueue) Swap(i, j int) { q[i], q[j] = q[j], q[i] }
func (q *eventQueue) Push(x any)   { *q = append(*q, x.(*event)) }
func (q *eventQueue) Pop() any {
	old := *q
	e := old[len(old)-1]
	*q = old[:len(old)-1]
	return e
}

type request struct {
	at  time.Duration
	key string
	in  int
}

type dbJob struct {
	in int
	f  *sp.Flight
}

type burst struct {
	start time.Duration
	n     int
}

type runner struct {
	cfg       Config
	policy    sp.Policy
	rng       *rand.Rand
	cdf       []float64
	keys      []string
	store     *sp.Store
	leases    *sp.LeaseService
	instances []*sp.Instance
	q         eventQueue
	seq       uint64
	now       time.Duration

	waiters  map[*sp.Flight][]*request
	busy     int
	dbQueue  []dbJob
	maxQueue int
	scripted int

	topk   *sp.TopK
	warmer *sp.Warmer
	ramp   sp.Ramp
	warmed map[*sp.Flight]bool
	polled map[*sp.Flight]bool

	// measurements
	latencies   []float64
	requests    int
	hits        int
	stale       int
	waited      int
	dbQueries   int
	lockCalls   int
	failOpen    int
	rejected    int
	dbBuckets   map[int64]int // 100 ms bucket -> queries issued
	reqBuckets  map[int64]int // 100 ms bucket -> requests answered
	missBuckets map[int64]int // 100 ms bucket -> requests not answered from the cache
	bursts      map[string]*burst
	burstSizes  []int
	trace       []TraceLine
}

func (r *runner) at(d time.Duration) time.Time { return sp.Epoch.Add(d) }

func (r *runner) push(e *event) {
	r.seq++
	e.seq = r.seq
	heap.Push(&r.q, e)
}

// KeyName is the name of the key of popularity rank i (0 is the hottest).
func KeyName(i int) string { return fmt.Sprintf("item-%04d", i) }

// Run simulates one configuration.
func Run(cfg Config) Result {
	p := sp.MustPolicy(cfg.Mode, cfg.TTL)
	p.LeaseRetry = cfg.LeaseRetry
	p.LockTimeout = cfg.LockTimeout
	p.LeaseTTL = time.Second
	p.LeaseMaxWait = 2 * time.Second
	if cfg.Jitter >= 0 {
		p.Jitter = cfg.Jitter
	}
	if cfg.PolicyChanges != nil {
		cfg.PolicyChanges(&p)
	}
	r := &runner{cfg: cfg, policy: p, rng: rand.New(rand.NewPCG(cfg.Seed, 0xc0ffee)), store: sp.NewStore(8),
		leases: sp.NewLeaseService(), waiters: map[*sp.Flight][]*request{}, dbBuckets: map[int64]int{},
		reqBuckets: map[int64]int{}, missBuckets: map[int64]int{}, bursts: map[string]*burst{}, warmed: map[*sp.Flight]bool{},
		polled: map[*sp.Flight]bool{}}
	for i := 0; i < cfg.Instances; i++ {
		r.instances = append(r.instances, sp.NewInstance(fmt.Sprintf("app-%d", i), r.store, cfg.Seed*1000+uint64(i)+1))
	}
	total := 0.0
	for i := 0; i < cfg.Keys; i++ {
		total += 1 / math.Pow(float64(i+1), cfg.ZipfS)
		r.cdf = append(r.cdf, total)
		r.keys = append(r.keys, KeyName(i))
	}
	for i := range r.cdf {
		r.cdf[i] /= total
	}
	if !cfg.NoSeed && cfg.Deploy == nil {
		for _, k := range r.keys {
			r.instances[0].Seed(&r.policy, k, "v1", 1, cfg.Cost, r.at(0))
		}
	}
	if cfg.Arrivals != nil {
		for i := range cfg.Arrivals {
			a := cfg.Arrivals[i]
			r.push(&event{at: a.At, kind: evArrival, req: &request{at: a.At, key: a.Key, in: a.Instance}})
		}
	} else {
		r.push(&event{at: r.nextGap(), kind: evArrival})
	}
	if cfg.RefreshTopK > 0 {
		r.topk = sp.NewTopK(2 * cfg.RefreshTopK)
		r.push(&event{at: 100 * time.Millisecond, kind: evRefreshTick})
	}
	if cfg.FlushAt > 0 {
		r.push(&event{at: cfg.FlushAt, kind: evFlush})
	}
	if d := cfg.Deploy; d != nil && d.WarmRate > 0 {
		r.warmer = sp.NewWarmer(append([]string(nil), r.keys...), d.WarmRate, d.WarmConcurrency, r.at(d.At))
		r.push(&event{at: d.At, kind: evWarmTick})
	}
	if d := cfg.Deploy; d != nil {
		r.ramp = sp.Ramp{Start: r.at(d.RampStart), Duration: d.RampDuration}
	}
	for r.q.Len() > 0 {
		e := heap.Pop(&r.q).(*event)
		r.now = e.at
		r.handle(e)
	}
	return r.result()
}

func (r *runner) nextGap() time.Duration {
	return time.Duration(r.rng.ExpFloat64() / r.cfg.Rate * float64(time.Second))
}

func (r *runner) pickKey() string {
	return r.keys[sort.SearchFloat64s(r.cdf, r.rng.Float64())]
}

func (r *runner) handle(e *event) {
	now := r.at(r.now)
	switch e.kind {
	case evArrival:
		req := e.req
		if req == nil {
			req = &request{at: r.now, key: r.pickKey(), in: r.rng.IntN(r.cfg.Instances)}
			if next := r.now + r.nextGap(); next < r.cfg.Duration {
				r.push(&event{at: next, kind: evArrival})
			}
		}
		r.requests++
		if r.topk != nil {
			r.topk.Add(req.key)
		}
		if r.cfg.Deploy != nil && !r.ramp.Routes(now, r.rng.Float64()) {
			r.answer(req, "hit") // still on the old, warm cluster
			return
		}
		in := r.instances[req.in]
		r.decide(req.in, in.Lookup(&r.policy, req.key, now), req)
	case evLeaseEval:
		reply := r.leases.Acquire(e.f.Key, r.instances[e.in].ID, r.policy.LeaseTTL, now)
		r.push(&event{at: r.now + r.cfg.LockRTT/2, kind: evLeaseReply, in: e.in, f: e.f, reply: reply})
	case evLeaseReply:
		r.decide(e.in, r.instances[e.in].OnLeaseReply(e.f, e.reply, now), nil)
	case evLeaseTimeout:
		r.decide(e.in, r.instances[e.in].OnLeaseTimeout(e.f, now), nil)
	case evRelease:
		r.leases.Release(e.key, e.token, now)
	case evRetry:
		r.decide(e.in, r.instances[e.in].Retry(e.f, now), nil)
	case evDBDone:
		r.busy--
		in := r.instances[e.in]
		res := in.Finish(e.f, "v1", 1, now)
		if res.Write != sp.Stored {
			r.rejected++
		}
		if res.Release > 0 {
			r.lockCalls++
			r.push(&event{at: r.now + r.cfg.LockRTT/2, kind: evRelease, key: e.f.Key, token: res.Release})
		}
		r.flightDone(e.f, "recomputed")
		if len(r.dbQueue) > 0 {
			j := r.dbQueue[0]
			r.dbQueue = r.dbQueue[1:]
			r.startDB(j)
		}
	case evRefreshTick:
		hot := r.topk.Top(r.cfg.RefreshTopK)
		keys := make([]string, len(hot))
		for i, h := range hot {
			keys[i] = h.Key
		}
		for _, k := range sp.RefreshDue(r.store, keys, r.cfg.RefreshLead, now) {
			r.decide(0, r.instances[0].StartRefresh(&r.policy, k, "refresh_ahead", now), nil)
		}
		if next := r.now + 100*time.Millisecond; next < r.cfg.Duration {
			r.push(&event{at: next, kind: evRefreshTick})
		}
	case evFlush:
		r.store.Flush()
	case evWarmTick:
		for {
			k, ok := r.warmer.Next(now)
			if !ok {
				break
			}
			in := r.scripted % r.cfg.Instances
			r.scripted++
			d := r.instances[in].StartRefresh(&r.policy, k, "warm", now)
			if d.Flight == nil {
				r.warmer.Done()
				continue
			}
			r.warmed[d.Flight] = true
			r.decide(in, d, nil)
		}
		if at := r.warmer.NextAt(); !at.IsZero() {
			next := at.Sub(sp.Epoch)
			if next <= r.now {
				next = r.now + time.Millisecond
			}
			r.push(&event{at: next, kind: evWarmTick})
		}
	}
}

// decide carries out one engine decision; req is the request it answers
// (nil for a flight's later steps).
func (r *runner) decide(in int, d sp.Decision, req *request) {
	switch d.Action {
	case sp.ActHit:
		if req != nil {
			r.answer(req, "hit")
		} else if d.Flight != nil { // the holder's value, found by a poll or just after a grant
			if d.Token > 0 {
				r.lockCalls++
				r.push(&event{at: r.now + r.cfg.LockRTT/2, kind: evRelease, key: d.Flight.Key, token: d.Token})
			}
			r.flightDone(d.Flight, "lease_waited")
		}
	case sp.ActStale:
		r.answer(req, "stale")
	case sp.ActJoin:
		r.waiters[d.Flight] = append(r.waiters[d.Flight], req)
		r.waited++
		return
	case sp.ActLoad, sp.ActLease, sp.ActRetry:
		if req != nil {
			r.waiters[d.Flight] = append(r.waiters[d.Flight], req)
		}
		r.step(in, d.Flight, d.Action)
	case sp.ActRelease:
		r.lockCalls++
		r.push(&event{at: r.now + r.cfg.LockRTT/2, kind: evRelease, key: d.Flight.Key, token: d.Token})
	}
	if d.Refresh != nil {
		r.step(in, d.Refresh, d.Next)
	}
}

func (r *runner) step(in int, f *sp.Flight, a sp.Action) {
	switch a {
	case sp.ActLoad:
		if f.FailOpen {
			r.failOpen++
		}
		r.dbQueries++
		r.dbBuckets[int64(r.now/(100*time.Millisecond))]++
		b := r.bursts[f.Key]
		if b == nil || r.now-b.start > r.cfg.TTL/2 {
			if b != nil {
				r.burstSizes = append(r.burstSizes, b.n)
			}
			b = &burst{start: r.now}
			r.bursts[f.Key] = b
		}
		b.n++
		j := dbJob{in: in, f: f}
		if r.busy < r.cfg.DBConnections {
			r.startDB(j)
		} else {
			r.dbQueue = append(r.dbQueue, j)
			r.maxQueue = max(r.maxQueue, len(r.dbQueue))
		}
	case sp.ActLease:
		r.lockCalls++
		r.push(&event{at: r.now + r.cfg.LockRTT/2, kind: evLeaseEval, in: in, f: f})
		if r.cfg.LockTimeout > 0 && r.cfg.LockTimeout < r.cfg.LockRTT {
			r.push(&event{at: r.now + r.cfg.LockTimeout, kind: evLeaseTimeout, in: in, f: f})
		}
	case sp.ActRetry:
		if !r.polled[f] { // the leader now waits for another instance's recompute
			r.polled[f] = true
			if ws := r.waiters[f]; len(ws) > 0 && !f.Background {
				r.waited++
			}
		}
		r.push(&event{at: r.now + r.cfg.LeaseRetry, kind: evRetry, in: in, f: f})
	}
}

func (r *runner) startDB(j dbJob) {
	r.busy++
	r.push(&event{at: r.now + r.cfg.Cost, kind: evDBDone, in: j.in, f: j.f})
}

// flightDone answers every request waiting on f. The first request (the
// leader) is answered with how the flight ended, the others as joined.
func (r *runner) flightDone(f *sp.Flight, how string) {
	if r.warmed[f] {
		delete(r.warmed, f)
		r.warmer.Done()
		r.push(&event{at: r.now, kind: evWarmTick})
	}
	ws := r.waiters[f]
	delete(r.waiters, f)
	delete(r.polled, f)
	for i, req := range ws {
		src := "joined"
		if i == 0 && !f.Background {
			src = how
		}
		r.answer(req, src)
	}
}

func (r *runner) answer(req *request, source string) {
	ms := float64(r.now-req.at+r.cfg.StoreRTT) / float64(time.Millisecond)
	r.latencies = append(r.latencies, ms)
	b := int64(r.now / (100 * time.Millisecond))
	r.reqBuckets[b]++
	switch source {
	case "hit":
		r.hits++
	case "stale":
		r.stale++
	default:
		r.missBuckets[b]++
	}
	if r.cfg.Record {
		r.trace = append(r.trace, TraceLine{AtMs: round(float64(req.at)/float64(time.Millisecond), 1), Instance: req.in,
			Source: source, LatencyMs: round(ms, 1)})
	}
}

func round(v float64, digits int) float64 {
	p := math.Pow(10, float64(digits))
	return math.Round(v*p) / p
}

func (r *runner) result() Result {
	res := Result{Name: r.cfg.Name, Mode: r.cfg.Mode, Instances: r.cfg.Instances, Requests: r.requests,
		StaleResponses: r.stale, Waited: r.waited, DBQueries: r.dbQueries, MaxDBQueue: r.maxQueue,
		LockCalls: r.lockCalls, FailOpen: r.failOpen, RejectedWrites: r.rejected, Trace: r.trace}
	if r.requests > 0 {
		res.HitPct = round(100*float64(r.hits)/float64(r.requests), 2)
	}
	peak := 0
	for _, n := range r.dbBuckets {
		peak = max(peak, n)
	}
	res.PeakDBQPS = float64(peak * 10)
	for _, b := range r.bursts {
		r.burstSizes = append(r.burstSizes, b.n)
	}
	for _, n := range r.burstSizes {
		res.MaxRecomputes = max(res.MaxRecomputes, n)
	}
	res.Refills = len(r.burstSizes)
	if res.Refills > 0 {
		res.RecomputesPer = round(float64(r.dbQueries)/float64(res.Refills), 2)
	}
	if r.cfg.SeriesStep > 0 {
		per := int64(r.cfg.SeriesStep / (100 * time.Millisecond))
		n := int64(r.cfg.Duration / r.cfg.SeriesStep)
		res.SeriesStepS = r.cfg.SeriesStep.Seconds()
		for i := int64(0); i < n; i++ {
			c := 0
			for b := i * per; b < (i+1)*per; b++ {
				c += r.dbBuckets[b]
			}
			res.DBQPSSeries = append(res.DBQPSSeries, round(float64(c)/r.cfg.SeriesStep.Seconds(), 0))
		}
	}
	if from := r.eventStart(); from > 0 {
		last := int64(-1)
		for b := int64(from / (100 * time.Millisecond)); b < int64(r.cfg.Duration/(100*time.Millisecond)); b++ {
			if n := r.reqBuckets[b]; n > 0 && float64(r.missBuckets[b]) > 0.01*float64(n) {
				last = b
			}
		}
		if last >= 0 {
			res.RecoverS = round(float64(last+1)*0.1-from.Seconds(), 2)
		}
	}
	lat := r.latencies
	res.P50Ms = round(sp.Percentile(lat, 50), 1)
	res.P95Ms = round(sp.Percentile(lat, 95), 1)
	res.P99Ms = round(sp.Percentile(lat, 99), 1)
	res.MaxMs = round(sp.Percentile(lat, 100), 1)
	return res
}

func (r *runner) eventStart() time.Duration {
	if r.cfg.FlushAt > 0 {
		return r.cfg.FlushAt
	}
	if r.cfg.Deploy != nil {
		return r.cfg.Deploy.At
	}
	return 0
}

// RunAll runs each configuration.
func RunAll(cfgs []Config) []Result {
	out := make([]Result, len(cfgs))
	for i, c := range cfgs {
		out[i] = Run(c)
	}
	return out
}

// ModeComparison is the main table: every protection on the same fleet
// and the same synchronized expiry of 1,000 hot keys.
func ModeComparison() []Config {
	refresh := MainWorkload("lease + refresh-ahead (top 100)", sp.ModeLease)
	refresh.RefreshTopK = 100
	return []Config{
		MainWorkload("none", sp.ModeNone),
		MainWorkload("singleflight", sp.ModeSingleFlight),
		MainWorkload("lease", sp.ModeLease),
		MainWorkload("xfetch (beta 1)", sp.ModeXFetch),
		MainWorkload("stale-while-revalidate", sp.ModeStale),
		refresh,
		MainWorkload("all + jitter", sp.ModeAll),
	}
}

// InstanceComparison shows why singleflight is not enough across a fleet,
// and what a slow lock service does to the lease: the first expiry wave
// only (14 s).
func InstanceComparison() []Config {
	mk := func(name, mode string, n int) Config {
		c := MainWorkload(name, mode)
		c.Instances, c.Duration, c.SeriesStep = n, 14*time.Second, 0
		return c
	}
	slow := mk("lease, lock service 250 ms", sp.ModeLease, 100)
	slow.LockRTT = 250 * time.Millisecond
	slowTO := mk("lease, lock 250 ms, 50 ms timeout", sp.ModeLease, 100)
	slowTO.LockRTT, slowTO.LockTimeout = 250*time.Millisecond, 50*time.Millisecond
	return []Config{
		mk("singleflight, 1 instance", sp.ModeSingleFlight, 1),
		mk("singleflight, 10 instances", sp.ModeSingleFlight, 10),
		mk("singleflight, 100 instances", sp.ModeSingleFlight, 100),
		mk("lease, 100 instances", sp.ModeLease, 100),
		slow,
		slowTO,
	}
}

// FlushComparison empties the whole cache at 3 s (TTL 60 s, so nothing
// expires on its own), and compares with a planned cut-over to a new
// cluster that is warmed up first and gets traffic gradually.
func FlushComparison() []Config {
	mk := func(name, mode string) Config {
		c := MainWorkload(name, mode)
		c.TTL, c.Duration, c.FlushAt, c.SeriesStep = 60*time.Second, 12*time.Second, 3*time.Second, 0
		return c
	}
	deploy := mk("new cluster: warm-up 500 keys/s, then 5 s ramp (all)", sp.ModeAll)
	deploy.FlushAt = 0
	deploy.Deploy = &Deploy{At: 3 * time.Second, WarmRate: 500, WarmConcurrency: 100, RampStart: 5 * time.Second,
		RampDuration: 5 * time.Second}
	cold := mk("new cluster: no warm-up, all traffic at once (all)", sp.ModeAll)
	cold.FlushAt = 0
	cold.Deploy = &Deploy{At: 3 * time.Second, RampStart: 3 * time.Second}
	return []Config{
		mk("flush, none", sp.ModeNone),
		mk("flush, singleflight", sp.ModeSingleFlight),
		mk("flush, lease", sp.ModeLease),
		mk("flush, all + jitter", sp.ModeAll),
		cold,
		deploy,
	}
}

// Workload describes MainWorkload for the golden files and the printout.
func Workload() map[string]any {
	c := MainWorkload("", sp.ModeNone)
	return map[string]any{
		"instances":         c.Instances,
		"requests_per_s":    c.Rate,
		"hot_keys":          c.Keys,
		"key_popularity":    "Zipf s = 1 (the hottest key gets 13% of requests)",
		"ttl_s":             c.TTL.Seconds(),
		"duration_s":        c.Duration.Seconds(),
		"recompute_ms":      c.Cost.Milliseconds(),
		"db_connections":    c.DBConnections,
		"db_max_qps":        float64(c.DBConnections) / c.Cost.Seconds(),
		"cache_rtt_ms":      c.StoreRTT.Milliseconds(),
		"lock_rtt_ms":       c.LockRTT.Milliseconds(),
		"lease_ttl_ms":      1000,
		"lease_retry_ms":    c.LeaseRetry.Milliseconds(),
		"start":             "every key written at t = 0 (same TTL, so they all expire together)",
		"stale_window_s":    c.TTL.Seconds(),
		"jitter_in_all_pct": 20,
	}
}

// Table formats results for the terminal (and the README).
func Table(rows []Result, kind string) string {
	var sb strings.Builder
	switch kind {
	case "instances":
		fmt.Fprintf(&sb, "%-36s %12s %10s %10s %8s %9s %8s %10s\n", "configuration", "recomp/exp", "max/exp", "peak DB/s", "p99 ms", "lock calls", "fail-open", "DB queries")
		for _, r := range rows {
			fmt.Fprintf(&sb, "%-36s %12.2f %10d %10.0f %8.1f %9d %8d %10d\n", r.Name, r.RecomputesPer, r.MaxRecomputes,
				r.PeakDBQPS, r.P99Ms, r.LockCalls, r.FailOpen, r.DBQueries)
		}
	case "flush":
		fmt.Fprintf(&sb, "%-52s %10s %10s %9s %8s %8s %8s %9s\n", "configuration", "DB queries", "peak DB/s", "max queue", "p50 ms", "p99 ms", "max ms", "recover")
		for _, r := range rows {
			fmt.Fprintf(&sb, "%-52s %10d %10.0f %9d %8.1f %8.1f %8.1f %8.2fs\n", r.Name, r.DBQueries, r.PeakDBQPS, r.MaxDBQueue,
				r.P50Ms, r.P99Ms, r.MaxMs, r.RecoverS)
		}
	default:
		fmt.Fprintf(&sb, "%-32s %10s %10s %9s %8s %8s %8s %8s %10s %8s\n", "configuration", "peak DB/s", "DB queries", "max queue", "p50 ms", "p95 ms", "p99 ms", "stale", "recomp/exp", "max/exp")
		for _, r := range rows {
			fmt.Fprintf(&sb, "%-32s %10.0f %10d %9d %8.1f %8.1f %8.1f %8d %10.2f %8d\n", r.Name, r.PeakDBQPS, r.DBQueries,
				r.MaxDBQueue, r.P50Ms, r.P95Ms, r.P99Ms, r.StaleResponses, r.RecomputesPer, r.MaxRecomputes)
		}
	}
	return sb.String()
}

// SortedKeys returns the keys of m in order.
func SortedKeys[V any](m map[string]V) []string {
	out := make([]string, 0, len(m))
	for k := range m {
		out = append(out, k)
	}
	sort.Strings(out)
	return out
}
