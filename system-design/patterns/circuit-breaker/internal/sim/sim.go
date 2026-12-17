// Package sim is a deterministic discrete-event simulation of many client
// instances calling one dependency through circuit breakers, on a virtual
// clock.
//
// It drives the real code of the lesson (Breaker with its count and time
// windows, RetryBudget and Backoff) with a modelled workload: Poisson
// arrivals spread over 1, 10 or 100 client instances, each with its own
// breaker, and a dependency that is healthy, then slow, then failing, then
// browning out, then healthy again. Nothing sleeps and nothing touches the
// network, so a 60-second outage of 60,000 requests runs in well under a
// second and gives the same numbers on every run.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"container/heap"
	"errors"
	"fmt"
	"math"
	"math/rand/v2"
	"sort"
	"strings"
	"time"

	cb "tutorials/system-design/patterns/circuit-breaker"
)

// Phase is one stretch of the dependency's behaviour.
type Phase struct {
	Name  string
	Start time.Duration
	End   time.Duration
	// Base + exponential(Mean) is the service time; FailRate is the share
	// of calls that fail (after the service time).
	Base     time.Duration
	Mean     time.Duration
	FailRate float64
	// Capacity is how many calls per second the dependency can serve (0:
	// unlimited). Above it, the share of calls beyond capacity fails too
	// (1 - Capacity/load, load measured over the last second), so extra
	// load from retries makes an overloaded dependency fail more.
	Capacity float64
}

// DefaultPhases is the outage used by the load test: 10 s healthy, 10 s
// slow (every call takes 1.5 s or more, so it hits the 1 s timeout), 10 s
// failing fast (503 in about 5 ms), 10 s browning out (half its hosts are
// gone, so it can serve only 400 calls per second and fails the rest),
// then 20 s healthy again.
func DefaultPhases() []Phase {
	healthy := func(name string, a, b time.Duration) Phase {
		return Phase{Name: name, Start: a, End: b, Base: 8 * time.Millisecond, Mean: 12 * time.Millisecond, FailRate: 0.005}
	}
	return []Phase{
		healthy("healthy", 0, 10*time.Second),
		{Name: "slow", Start: 10 * time.Second, End: 20 * time.Second, Base: 1500 * time.Millisecond, Mean: time.Second, FailRate: 0.005},
		{Name: "failing", Start: 20 * time.Second, End: 30 * time.Second, Base: 3 * time.Millisecond, Mean: 2 * time.Millisecond, FailRate: 1},
		{Name: "brownout", Start: 30 * time.Second, End: 40 * time.Second, Base: 8 * time.Millisecond, Mean: 12 * time.Millisecond, FailRate: 0.005, Capacity: 400},
		healthy("recovered", 40*time.Second, 60*time.Second),
	}
}

// OutageStart and RecoveredAt bound the outage in DefaultPhases.
const (
	OutageStart = 10 * time.Second
	RecoveredAt = 40 * time.Second
)

// Breaker kinds.
const (
	BreakerOff   = "off"
	BreakerCount = "count"
	BreakerTime  = "time"
)

// Config is one simulated run.
type Config struct {
	Name      string
	Instances int    // client instances, each with its own breaker and retry budget
	Breaker   string // off, count or time
	// MaxAttempts counts the first try; 1 means no retries.
	MaxAttempts int
	// RetryBudget is the share of requests that may be retried (0.1 =
	// 10%); 0 with MaxAttempts > 1 means unlimited retries.
	RetryBudget float64
	// BreakerAroundRetries puts the breaker around the whole retry loop
	// (one outcome per request) instead of around each attempt: the wrong order.
	BreakerAroundRetries bool
	Rate                 float64       // requests per second over all instances (Poisson)
	Duration             time.Duration // how long requests arrive
	Timeout              time.Duration // per-attempt timeout
	Phases               []Phase
	Seed                 uint64
	// OutageFrom and OutageTo bound the outage for the measurements
	// (0: OutageStart and RecoveredAt of DefaultPhases).
	OutageFrom, OutageTo time.Duration
	// MaxOpen and OpenBackoff override BreakerConfig (0: keep its values).
	MaxOpen     time.Duration
	OpenBackoff float64
}

// BreakerConfig returns the breaker config the simulation uses for kind.
func BreakerConfig(kind string) cb.Config {
	c := cb.DefaultConfig("dependency")
	if kind == BreakerTime {
		c = cb.DefaultTimeConfig("dependency")
	}
	c.MaxOpenDuration = 10 * time.Second
	c.OpenJitter = 0.2
	return c
}

// Result is what one run measured. Latency covers every request, failed
// and rejected ones included (a rejected request costs about 0 ms, a
// timed-out one its timeout).
type Result struct {
	Name               string  `json:"name"`
	Instances          int     `json:"instances"`
	Breaker            string  `json:"breaker"`
	Requests           int     `json:"requests"`
	Succeeded          int     `json:"succeeded"`
	SuccessPct         float64 `json:"success_pct"`
	Rejected           int     `json:"rejected_by_breaker"`
	Attempts           int     `json:"attempts"`
	AttemptsPerRequest float64 `json:"attempts_per_request"`
	DepCallsPerSecond  float64 `json:"dependency_calls_per_s_during_outage"`
	DetectS            float64 `json:"first_open_after_outage_s"` // -1: never opened
	RecoverS           float64 `json:"time_to_recover_s"`         // -1: never recovered
	P50Ms              float64 `json:"p50_ms"`
	P95Ms              float64 `json:"p95_ms"`
	P99Ms              float64 `json:"p99_ms"`
	PeakInflight       int     `json:"peak_inflight_calls"`
	AvgInflight        float64 `json:"avg_inflight_calls_during_outage"`
	Opens              int     `json:"opens"`
	RetriesDenied      int     `json:"retries_denied_by_budget"`
}

// ---------------------------------------------------------------------------
// event queue

type eventKind int

const (
	evArrival eventKind = iota
	evAttemptDone
	evRetry
)

type event struct {
	at   time.Duration
	seq  int
	kind eventKind
	req  *request
	att  *attempt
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
	arrival  time.Duration
	inst     *instance
	attempts int
	permit   *cb.Permit // BreakerAroundRetries: one permit for the whole request
}

type attempt struct {
	req    *request
	permit *cb.Permit
	failed bool
	dur    time.Duration
}

type instance struct {
	br     *cb.Breaker
	budget *cb.RetryBudget
}

var errDependency = errors.New("dependency failed")

type runner struct {
	cfg       Config
	clock     *cb.ManualClock
	q         eventQueue
	seq       int
	now       time.Duration
	insts     []*instance
	model     *rand.Rand
	backoff   *rand.Rand
	inflight  int
	starts    []time.Duration // attempt start times in the last second (for Capacity)
	busy      float64         // integral of inflight over the outage, in call-seconds
	res       Result
	samples   []float64
	firstOpen time.Duration
	buckets   map[int][2]int // half-second bucket of arrival -> {requests, succeeded}
}

func (r *runner) push(at time.Duration, kind eventKind, req *request, att *attempt) {
	r.seq++
	heap.Push(&r.q, &event{at: at, seq: r.seq, kind: kind, req: req, att: att})
}

func (r *runner) phase(t time.Duration) Phase {
	for _, p := range r.cfg.Phases {
		if t >= p.Start && t < p.End {
			return p
		}
	}
	return r.cfg.Phases[len(r.cfg.Phases)-1]
}

// Run simulates one configuration.
func Run(cfg Config) Result {
	if cfg.Instances < 1 {
		cfg.Instances = 1
	}
	if cfg.MaxAttempts < 1 {
		cfg.MaxAttempts = 1
	}
	if len(cfg.Phases) == 0 {
		cfg.Phases = DefaultPhases()
	}
	if cfg.OutageTo == 0 {
		cfg.OutageFrom, cfg.OutageTo = OutageStart, RecoveredAt
	}
	r := &runner{cfg: cfg, clock: cb.NewManualClock(cb.Epoch), firstOpen: -1, buckets: map[int][2]int{},
		model:   rand.New(rand.NewPCG(cfg.Seed, 11)),
		backoff: rand.New(rand.NewPCG(cfg.Seed, 13))}
	r.res = Result{Name: cfg.Name, Instances: cfg.Instances, Breaker: cfg.Breaker}
	for i := 0; i < cfg.Instances; i++ {
		inst := &instance{}
		if cfg.Breaker != BreakerOff {
			bc := BreakerConfig(cfg.Breaker)
			if cfg.MaxOpen > 0 {
				bc.MaxOpenDuration = cfg.MaxOpen
			}
			if cfg.OpenBackoff > 0 {
				bc.OpenBackoff = cfg.OpenBackoff
			}
			bc.Name = fmt.Sprintf("instance-%d", i)
			bc.Clock = r.clock
			bc.Rand = rand.New(rand.NewPCG(cfg.Seed, uint64(1000+i)))
			bc.OnEvent = func(e cb.Event) {
				if e.Kind == cb.EventTransition && e.To == cb.Open {
					r.res.Opens++
					if r.firstOpen < 0 && r.now >= cfg.OutageFrom {
						r.firstOpen = r.now
					}
				}
			}
			inst.br = cb.MustNew(bc)
		}
		if cfg.MaxAttempts > 1 && cfg.RetryBudget > 0 {
			inst.budget = cb.NewRetryBudget(cfg.RetryBudget, 0, 10, r.clock)
		}
		r.insts = append(r.insts, inst)
	}

	arrivals := rand.New(rand.NewPCG(cfg.Seed, 7))
	t, n := time.Duration(0), 0
	for {
		t += time.Duration(arrivals.ExpFloat64() / cfg.Rate * float64(time.Second))
		if t >= cfg.Duration {
			break
		}
		r.push(t, evArrival, &request{arrival: t, inst: r.insts[n%cfg.Instances]}, nil)
		n++
	}
	for r.q.Len() > 0 {
		e := heap.Pop(&r.q).(*event)
		lo, hi := max(r.now, cfg.OutageFrom), min(e.at, cfg.OutageTo)
		if hi > lo {
			r.busy += float64(r.inflight) * (hi - lo).Seconds()
		}
		r.now = e.at
		r.clock.Set(cb.Epoch.Add(e.at))
		switch e.kind {
		case evArrival:
			r.res.Requests++
			if e.req.inst.budget != nil {
				e.req.inst.budget.Deposit()
			}
			if cfg.BreakerAroundRetries && e.req.inst.br != nil {
				p, err := e.req.inst.br.Acquire()
				if err != nil {
					r.res.Rejected++
					r.finish(e.req, false)
					continue
				}
				e.req.permit = p
			}
			r.start(e.req)
		case evRetry:
			r.start(e.req)
		case evAttemptDone:
			r.done(e.att)
		}
	}
	return r.result()
}

func (r *runner) start(req *request) {
	req.attempts++
	var permit *cb.Permit
	if req.inst.br != nil && !r.cfg.BreakerAroundRetries {
		p, err := req.inst.br.Acquire()
		if err != nil {
			r.res.Rejected++
			r.finish(req, false)
			return
		}
		permit = p
	}
	ph := r.phase(r.now)
	lat := ph.Base + time.Duration(r.model.ExpFloat64()*float64(ph.Mean))
	r.starts = append(r.starts, r.now)
	cut := 0
	for cut < len(r.starts) && r.starts[cut] <= r.now-time.Second {
		cut++
	}
	r.starts = r.starts[cut:]
	failRate := ph.FailRate
	if load := float64(len(r.starts)); ph.Capacity > 0 && load > ph.Capacity {
		failRate = 1 - (1-failRate)*ph.Capacity/load
	}
	failed := r.model.Float64() < failRate
	if lat > r.cfg.Timeout {
		lat, failed = r.cfg.Timeout, true
	}
	r.res.Attempts++
	if r.now >= r.cfg.OutageFrom && r.now < r.cfg.OutageTo {
		r.res.DepCallsPerSecond++
	}
	r.inflight++
	if r.inflight > r.res.PeakInflight {
		r.res.PeakInflight = r.inflight
	}
	r.push(r.now+lat, evAttemptDone, req, &attempt{req: req, permit: permit, failed: failed, dur: lat})
}

func (r *runner) done(a *attempt) {
	r.inflight--
	var err error
	if a.failed {
		err = errDependency
	}
	if a.permit != nil {
		a.permit.Record(err, a.dur)
	}
	req := a.req
	if !a.failed {
		r.finish(req, true)
		return
	}
	if req.attempts < r.cfg.MaxAttempts {
		if req.inst.budget == nil || req.inst.budget.TryWithdraw() {
			wait := cb.Backoff(req.attempts, 10*time.Millisecond, 200*time.Millisecond, r.backoff)
			r.push(r.now+wait, evRetry, req, nil)
			return
		}
		r.res.RetriesDenied++
	}
	r.finish(req, false)
}

func (r *runner) finish(req *request, ok bool) {
	if req.permit != nil {
		var err error
		if !ok {
			err = errDependency
		}
		req.permit.Record(err, r.now-req.arrival)
	}
	if ok {
		r.res.Succeeded++
	}
	r.samples = append(r.samples, float64(r.now-req.arrival)/float64(time.Millisecond))
	b := int(req.arrival / (500 * time.Millisecond))
	c := r.buckets[b]
	c[0]++
	if ok {
		c[1]++
	}
	r.buckets[b] = c
}

func (r *runner) result() Result {
	res := r.res
	res.SuccessPct = round(100*float64(res.Succeeded)/float64(max(res.Requests, 1)), 2)
	res.AttemptsPerRequest = round(float64(res.Attempts)/float64(max(res.Requests, 1)), 3)
	res.DepCallsPerSecond = round(res.DepCallsPerSecond/(r.cfg.OutageTo-r.cfg.OutageFrom).Seconds(), 1)
	res.AvgInflight = round(r.busy/(r.cfg.OutageTo-r.cfg.OutageFrom).Seconds(), 1)
	res.P50Ms = round(cb.Percentile(r.samples, 50), 1)
	res.P95Ms = round(cb.Percentile(r.samples, 95), 1)
	res.P99Ms = round(cb.Percentile(r.samples, 99), 1)
	res.DetectS = -1
	if r.firstOpen >= 0 {
		res.DetectS = round((r.firstOpen - r.cfg.OutageFrom).Seconds(), 3)
	}
	// Time to recover: the first half-second bucket after the dependency
	// recovered from which every later bucket has at least 95% success.
	res.RecoverS = -1
	first := int(r.cfg.OutageTo / (500 * time.Millisecond))
	last := int((r.cfg.Duration - 1) / (500 * time.Millisecond))
	bad := func(b int) bool {
		c := r.buckets[b]
		return c[0] > 0 && float64(c[1]) < 0.95*float64(c[0])
	}
	for b := first; b <= last && res.RecoverS < 0; b++ {
		ok := true
		for c := b; c <= last && ok; c++ {
			ok = !bad(c)
		}
		if ok {
			res.RecoverS = float64(b-first) / 2
		}
	}
	return res
}

func round(v float64, digits int) float64 {
	p := math.Pow(10, float64(digits))
	return math.Round(v*p) / p
}

// workload returns the shared workload settings.
func workload(name string, instances int, breaker string, seed uint64) Config {
	return Config{Name: name, Instances: instances, Breaker: breaker, MaxAttempts: 1, Rate: 1000,
		Duration: 60 * time.Second, Timeout: time.Second, Phases: DefaultPhases(), Seed: seed}
}

// BreakerComparison is the main load-test table: 1, 10 and 100 client
// instances, each with no breaker, a count window and a time window.
func BreakerComparison() []Config {
	var out []Config
	for _, n := range []int{1, 10, 100} {
		for _, kind := range []string{BreakerOff, BreakerCount, BreakerTime} {
			label := map[string]string{BreakerOff: "no breaker", BreakerCount: "count window", BreakerTime: "time window"}[kind]
			out = append(out, workload(fmt.Sprintf("%d x %s", n, label), n, kind, 42))
		}
	}
	return out
}

// RetryComparison shows retries with and without a budget, and the breaker
// in the wrong place (around the retry loop), on 10 instances.
func RetryComparison() []Config {
	mk := func(name, breaker string, attempts int, budget float64, around bool) Config {
		c := workload(name, 10, breaker, 42)
		c.MaxAttempts, c.RetryBudget, c.BreakerAroundRetries = attempts, budget, around
		return c
	}
	return []Config{
		mk("breaker, 1 try", BreakerCount, 1, 0, false),
		mk("breaker, 3 tries, no budget", BreakerCount, 3, 0, false),
		mk("breaker, 3 tries, 10% budget", BreakerCount, 3, 0.1, false),
		mk("no breaker, 3 tries, no budget", BreakerOff, 3, 0, false),
		mk("breaker around retries, 3 tries", BreakerCount, 3, 0, true),
	}
}

// OpenDurationComparison shows what the exponential open duration buys
// (fewer probes to a dependency that is still down) and what it costs
// (slower recovery), on 10 instances with count windows, for a long
// outage: 10 s healthy, 90 s failing fast, 40 s healthy.
func OpenDurationComparison() []Config {
	phases := []Phase{
		{Name: "healthy", Start: 0, End: 10 * time.Second, Base: 8 * time.Millisecond, Mean: 12 * time.Millisecond, FailRate: 0.005},
		{Name: "failing", Start: 10 * time.Second, End: 100 * time.Second, Base: 3 * time.Millisecond, Mean: 2 * time.Millisecond, FailRate: 1},
		{Name: "recovered", Start: 100 * time.Second, End: 140 * time.Second, Base: 8 * time.Millisecond, Mean: 12 * time.Millisecond, FailRate: 0.005},
	}
	mk := func(name string, backoff float64, maxOpen time.Duration) Config {
		c := workload(name, 10, BreakerCount, 42)
		c.Phases, c.Duration, c.OutageFrom, c.OutageTo = phases, 140*time.Second, 10*time.Second, 100*time.Second
		c.OpenBackoff, c.MaxOpen = backoff, maxOpen
		return c
	}
	return []Config{
		mk("fixed 1 s", 1, time.Second),
		mk("1 s doubling to 10 s", 2, 10*time.Second),
		mk("1 s doubling to 60 s", 2, 60*time.Second),
	}
}

// RunAveraged runs cfg once per seed and averages the numbers, for
// comparisons where the timing of one run (when the last open period
// happens to end) would hide the trend.
func RunAveraged(cfg Config, seeds []uint64) Result {
	var sum Result
	for _, seed := range seeds {
		cfg.Seed = seed
		r := Run(cfg)
		sum.Requests += r.Requests
		sum.Succeeded += r.Succeeded
		sum.Rejected += r.Rejected
		sum.Attempts += r.Attempts
		sum.Opens += r.Opens
		sum.SuccessPct += r.SuccessPct
		sum.DepCallsPerSecond += r.DepCallsPerSecond
		sum.DetectS += r.DetectS
		sum.RecoverS += r.RecoverS
		sum.P50Ms += r.P50Ms
		sum.P95Ms += r.P95Ms
		sum.P99Ms += r.P99Ms
		sum.AvgInflight += r.AvgInflight
		sum.PeakInflight = max(sum.PeakInflight, r.PeakInflight)
	}
	n := float64(len(seeds))
	out := Result{Name: cfg.Name, Instances: cfg.Instances, Breaker: cfg.Breaker,
		Requests: sum.Requests, Succeeded: sum.Succeeded, Rejected: sum.Rejected, Attempts: sum.Attempts,
		Opens: int(math.Round(float64(sum.Opens) / n)), PeakInflight: sum.PeakInflight}
	out.SuccessPct = round(sum.SuccessPct/n, 2)
	out.AttemptsPerRequest = round(float64(sum.Attempts)/float64(max(sum.Requests, 1)), 3)
	out.DepCallsPerSecond = round(sum.DepCallsPerSecond/n, 1)
	out.DetectS = round(sum.DetectS/n, 3)
	out.RecoverS = round(sum.RecoverS/n, 2)
	out.P50Ms = round(sum.P50Ms/n, 1)
	out.P95Ms = round(sum.P95Ms/n, 1)
	out.P99Ms = round(sum.P99Ms/n, 1)
	out.AvgInflight = round(sum.AvgInflight/n, 1)
	return out
}

// OpenDurationSeeds are the seeds averaged in the open-duration comparison.
var OpenDurationSeeds = []uint64{1, 2, 3, 4, 5, 6, 7, 8}

// RunAll runs configurations in order.
func RunAll(cfgs []Config) []Result {
	out := make([]Result, len(cfgs))
	for i, c := range cfgs {
		out[i] = Run(c)
	}
	return out
}

// Workload describes DefaultPhases for golden files and the README.
func Workload() map[string]any {
	var phases []map[string]any
	for _, p := range DefaultPhases() {
		phases = append(phases, map[string]any{"name": p.Name, "from_s": p.Start.Seconds(), "to_s": p.End.Seconds(),
			"latency": fmt.Sprintf("%s + exp(%s)", p.Base, p.Mean), "fail_rate": p.FailRate, "capacity_per_s": p.Capacity})
	}
	bc := BreakerConfig(BreakerCount)
	return map[string]any{
		"rate_per_s": 1000, "duration_s": 60, "timeout_ms": 1000, "phases": phases,
		"breaker": fmt.Sprintf("count: last %d calls, time: 10 x 1 s buckets; min %d calls; open at %.0f%% failures or %.0f%% calls >= %s; %d probes; open %s doubling to %s, jitter %.0f%%",
			bc.WindowSize, bc.MinimumCalls, bc.FailureRateThreshold, bc.SlowCallRateThreshold, bc.SlowCallDuration,
			bc.HalfOpenProbes, bc.OpenDuration, bc.MaxOpenDuration, 100*bc.OpenJitter),
	}
}

// Table formats results as a fixed-width text table.
func Table(rows []Result, retries bool) string {
	var sb strings.Builder
	if retries {
		fmt.Fprintf(&sb, "%-32s %8s %9s %11s %8s %8s %9s %6s %6s\n", "configuration", "success", "tries/req", "dep calls/s", "open at", "p99 ms", "in-flight", "opens", "denied")
	} else {
		fmt.Fprintf(&sb, "%-20s %8s %11s %8s %8s %7s %7s %7s %9s %6s\n", "configuration", "success", "dep calls/s", "open at", "recover", "p50 ms", "p95 ms", "p99 ms", "in-flight", "opens")
	}
	for _, r := range rows {
		if retries {
			fmt.Fprintf(&sb, "%-32s %7.2f%% %9.2f %11.0f %8s %8.1f %9.1f %6d %6d\n", r.Name, r.SuccessPct, r.AttemptsPerRequest,
				r.DepCallsPerSecond, secs(r.DetectS), r.P99Ms, r.AvgInflight, r.Opens, r.RetriesDenied)
			continue
		}
		fmt.Fprintf(&sb, "%-20s %7.2f%% %11.0f %8s %8s %7.1f %7.1f %7.1f %9.1f %6d\n", r.Name, r.SuccessPct, r.DepCallsPerSecond,
			secs(r.DetectS), secs(r.RecoverS), r.P50Ms, r.P95Ms, r.P99Ms, r.AvgInflight, r.Opens)
	}
	return sb.String()
}

func secs(v float64) string {
	if v < 0 {
		return "-"
	}
	return fmt.Sprintf("%.2fs", v)
}

// SortedKeys is a small helper for printing maps deterministically.
func SortedKeys[V any](m map[string]V) []string {
	out := make([]string, 0, len(m))
	for k := range m {
		out = append(out, k)
	}
	sort.Strings(out)
	return out
}
