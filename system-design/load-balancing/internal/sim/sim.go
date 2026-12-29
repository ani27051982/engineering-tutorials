// Package sim is a deterministic discrete-event simulation of a load
// balancer in front of heterogeneous backends, on a virtual clock.
//
// It drives the real code of this lesson (the strategies, Backend's
// active counters, OutlierDetector, RetryBudget and Backoff) with a
// modelled workload: Poisson arrivals, backends with a fixed number of
// workers and exponential service times, a background error rate, a slow
// backend, a flapping backend, a dead backend and load shedding. Nothing
// sleeps and nothing touches the network, so a 30-second workload of tens
// of thousands of requests runs in milliseconds and gives the same numbers
// on every run (the regression golden files depend on that).
//
// Author: Animesh Kumar Dubey
package sim

import (
	"container/heap"
	"fmt"
	"math"
	"math/rand/v2"
	"time"

	lb "tutorials/system-design/load-balancing"
)

// Flap makes a backend alternate between Up (normal) and Down. While down,
// a request fails with 503 after Service with probability ErrorRate.
type Flap struct {
	Up, Down  time.Duration
	ErrorRate float64
	Service   time.Duration
}

// BackendModel describes how one simulated backend behaves.
type BackendModel struct {
	Name        string
	Workers     int           // requests served in parallel; the rest queue
	MeanService time.Duration // exponential service time
	ErrorRate   float64       // background share of 500s
	QueueLimit  int           // 0: unbounded queue; else 503 when the queue is full (load shedding)
	HardDown    bool          // every request fails fast with 503 (crashed process behind a live port)
	Flap        *Flap
}

// Config is one simulated run.
type Config struct {
	Name     string
	Strategy string            // round-robin, least-connections or p2c
	Outlier  *lb.OutlierConfig // nil: no outlier detection
	// MaxAttempts counts the first try; 1 means no retries.
	MaxAttempts int
	// RetryBudget is the share of requests that may be retried (0.2 =
	// 20%); 0 with MaxAttempts > 1 means unlimited retries.
	RetryBudget       float64
	RetryMinPerSecond int
	Rate              float64       // arrivals per second (Poisson)
	Duration          time.Duration // how long requests arrive
	Timeout           time.Duration // per-try timeout seen by the proxy
	Seed              uint64
	Backends          []BackendModel
}

// Result is what one run measured. Latency covers every request, failed
// ones included (a timed-out request counts at its timeout).
type Result struct {
	Name          string         `json:"name"`
	Requests      int            `json:"requests"`
	Succeeded     int            `json:"succeeded"`
	Failed        int            `json:"failed"`
	ErrorRatePct  float64        `json:"error_rate_pct"`
	GoodputRPS    float64        `json:"goodput_rps"`
	P50Ms         float64        `json:"p50_ms"`
	P95Ms         float64        `json:"p95_ms"`
	P99Ms         float64        `json:"p99_ms"`
	Attempts      int            `json:"attempts"`
	Amplification float64        `json:"attempts_per_request"`
	Retries       int            `json:"retries"`
	RetriesDenied int            `json:"retries_denied_by_budget"`
	Ejections     int            `json:"ejections"`
	EjectedByName map[string]int `json:"ejections_by_backend,omitempty"`
	ByBackend     map[string]int `json:"attempts_by_backend"`
}

// ---------------------------------------------------------------------------
// event queue

type eventKind int

const (
	evArrival    eventKind = iota
	evComplete             // a try finishes without using a worker (fast failure)
	evWorkerDone           // a worker finishes a try
	evTimeout              // the per-try timeout fires
	evRetry                // a backed-off retry starts
)

type event struct {
	at   time.Duration
	seq  int
	kind eventKind
	t    *try
	req  *request
	code int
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
	attempts int
	tried    map[*lb.Backend]bool
}

type try struct {
	req  *request
	b    *backendSim
	done bool // finished from the proxy's point of view (answer or timeout)
}

type backendSim struct {
	model BackendModel
	be    *lb.Backend
	busy  int
	queue []*try
}

type world struct {
	cfg      Config
	vt       time.Duration
	seq      int
	events   eventQueue
	rng      *rand.Rand
	strategy lb.Strategy
	outlier  *lb.OutlierDetector
	budget   *lb.RetryBudget
	byLB     map[*lb.Backend]*backendSim
	res      Result
	samples  []float64
}

func (w *world) schedule(at time.Duration, e *event) {
	w.seq++
	e.at, e.seq = at, w.seq
	heap.Push(&w.events, e)
}

func (w *world) exp(mean time.Duration) time.Duration {
	return time.Duration(w.rng.ExpFloat64() * float64(mean))
}

// Run executes one configuration.
func Run(cfg Config) Result {
	if cfg.MaxAttempts < 1 {
		cfg.MaxAttempts = 1
	}
	base := time.Unix(1_700_000_000, 0)
	w := &world{cfg: cfg, rng: rand.New(rand.NewPCG(cfg.Seed, 0x5eed)), byLB: map[*lb.Backend]*backendSim{}}
	now := func() time.Time { return base.Add(w.vt) }
	w.res = Result{Name: cfg.Name, ByBackend: map[string]int{}}

	var bes []*lb.Backend
	for _, m := range cfg.Backends {
		be := lb.NewBackend(m.Name, 1)
		bes = append(bes, be)
		w.byLB[be] = &backendSim{model: m, be: be}
	}
	switch cfg.Strategy {
	case "round-robin":
		w.strategy = lb.NewRoundRobin(bes...)
	case "least-connections":
		w.strategy = lb.NewLeastConnections(bes...)
	case "p2c":
		w.strategy = lb.NewPowerOfTwoChoices(rand.New(rand.NewPCG(cfg.Seed, 2)), bes...)
	default:
		panic("sim: unknown strategy " + cfg.Strategy)
	}
	if cfg.Outlier != nil {
		w.outlier = lb.NewOutlierDetector(*cfg.Outlier, now, bes...)
		w.res.EjectedByName = map[string]int{}
		w.outlier.OnEject(func(e lb.Ejection) {
			w.res.Ejections++
			w.res.EjectedByName[e.Backend.Name]++
		})
	}
	if cfg.MaxAttempts > 1 && cfg.RetryBudget > 0 {
		w.budget = lb.NewRetryBudget(cfg.RetryBudget, cfg.RetryMinPerSecond, 20, now)
	}

	w.schedule(w.exp(time.Duration(float64(time.Second)/cfg.Rate)), &event{kind: evArrival})
	for w.events.Len() > 0 {
		e := heap.Pop(&w.events).(*event)
		w.vt = e.at
		switch e.kind {
		case evArrival:
			w.arrive()
		case evComplete:
			w.complete(e.t, e.code)
		case evWorkerDone:
			w.workerDone(e.t, e.code)
		case evTimeout:
			w.timeout(e.t)
		case evRetry:
			w.startTry(e.req)
		}
	}

	r := &w.res
	r.Requests = r.Succeeded + r.Failed
	if r.Requests > 0 {
		r.ErrorRatePct = round(100*float64(r.Failed)/float64(r.Requests), 2)
		r.Amplification = round(float64(r.Attempts)/float64(r.Requests), 3)
	}
	r.GoodputRPS = round(float64(r.Succeeded)/cfg.Duration.Seconds(), 1)
	r.P50Ms = round(lb.Percentile(w.samples, 50), 1)
	r.P95Ms = round(lb.Percentile(w.samples, 95), 1)
	r.P99Ms = round(lb.Percentile(w.samples, 99), 1)
	return *r
}

func round(v float64, digits int) float64 {
	p := math.Pow(10, float64(digits))
	return math.Round(v*p) / p
}

func (w *world) arrive() {
	if w.vt >= w.cfg.Duration {
		return
	}
	w.schedule(w.vt+w.exp(time.Duration(float64(time.Second)/w.cfg.Rate)), &event{kind: evArrival})
	if w.budget != nil {
		w.budget.Deposit()
	}
	w.startTry(&request{arrival: w.vt, tried: map[*lb.Backend]bool{}})
}

func (w *world) alive(b *lb.Backend) bool { return w.outlier == nil || w.outlier.Alive(b) }

func (w *world) startTry(req *request) {
	be, err := w.strategy.Pick("", func(b *lb.Backend) bool { return !req.tried[b] && w.alive(b) })
	if err != nil && len(req.tried) > 0 {
		be, err = w.strategy.Pick("", w.alive)
	}
	if err != nil {
		w.finish(req, false) // 503: no backend
		return
	}
	bs := w.byLB[be]
	req.tried[be] = true
	req.attempts++
	w.res.Attempts++
	w.res.ByBackend[be.Name]++
	be.Acquire()
	t := &try{req: req, b: bs}
	w.schedule(w.vt+w.cfg.Timeout, &event{kind: evTimeout, t: t})

	m := bs.model
	switch {
	case m.HardDown:
		w.schedule(w.vt+time.Millisecond, &event{kind: evComplete, t: t, code: 503})
	case m.Flap != nil && w.flapDown(m.Flap) && w.rng.Float64() < m.Flap.ErrorRate:
		w.schedule(w.vt+m.Flap.Service, &event{kind: evComplete, t: t, code: 503})
	case bs.busy < m.Workers:
		w.serve(bs, t)
	case m.QueueLimit > 0 && len(bs.queue) >= m.QueueLimit:
		w.schedule(w.vt+500*time.Microsecond, &event{kind: evComplete, t: t, code: 503})
	default:
		bs.queue = append(bs.queue, t)
	}
}

func (w *world) flapDown(f *Flap) bool {
	period := f.Up + f.Down
	return w.vt%period >= f.Up
}

func (w *world) serve(bs *backendSim, t *try) {
	bs.busy++
	code := 200
	if w.rng.Float64() < bs.model.ErrorRate {
		code = 500
	}
	w.schedule(w.vt+w.exp(bs.model.MeanService), &event{kind: evWorkerDone, t: t, code: code})
}

func (w *world) workerDone(t *try, code int) {
	bs := t.b
	bs.busy--
	w.complete(t, code)
	// Take the next queued try whose client is still waiting. Tries that
	// already timed out are dropped here, as a server drops a request
	// whose connection was reset while it sat in the accept queue.
	for len(bs.queue) > 0 {
		next := bs.queue[0]
		bs.queue = bs.queue[1:]
		if !next.done {
			w.serve(bs, next)
			break
		}
	}
}

func (w *world) complete(t *try, code int) {
	if t.done {
		return // the proxy already gave up on this try (timeout); wasted work
	}
	t.done = true
	t.b.be.Release()
	ok := code < 500
	if w.outlier != nil {
		w.outlier.Record(t.b.be, ok)
	}
	if ok {
		w.finish(t.req, true)
		return
	}
	if code == 500 {
		w.finish(t.req, false) // RetryPolicy retries 502, 503 and 504 by default, not 500
		return
	}
	w.retryOrFail(t.req)
}

func (w *world) timeout(t *try) {
	if t.done {
		return
	}
	t.done = true
	t.b.be.Release()
	if w.outlier != nil {
		w.outlier.Record(t.b.be, false)
	}
	w.retryOrFail(t.req)
}

func (w *world) retryOrFail(req *request) {
	if req.attempts < w.cfg.MaxAttempts {
		if w.budget == nil || w.budget.TryWithdraw() {
			w.res.Retries++
			d := lb.Backoff(req.attempts, 5*time.Millisecond, 50*time.Millisecond, w.rng)
			w.schedule(w.vt+d, &event{kind: evRetry, req: req})
			return
		}
		w.res.RetriesDenied++
	}
	w.finish(req, false)
}

func (w *world) finish(req *request, ok bool) {
	if ok {
		w.res.Succeeded++
	} else {
		w.res.Failed++
	}
	w.samples = append(w.samples, float64(w.vt-req.arrival)/float64(time.Millisecond))
}

// ---------------------------------------------------------------------------
// the workloads behind make load-test and the golden files

// HeterogeneousPool is four normal backends, one slow backend (10x the
// service time) and one flapping backend (6 s up, 4 s returning 503 to 90%
// of requests in 2 ms).
func HeterogeneousPool() []BackendModel {
	normal := func(n string) BackendModel {
		return BackendModel{Name: n, Workers: 4, MeanService: 20 * time.Millisecond, ErrorRate: 0.001}
	}
	return []BackendModel{
		normal("n1"), normal("n2"), normal("n3"), normal("n4"),
		{Name: "slow", Workers: 4, MeanService: 200 * time.Millisecond, ErrorRate: 0.001},
		{Name: "flaky", Workers: 4, MeanService: 20 * time.Millisecond, ErrorRate: 0.001,
			Flap: &Flap{Up: 6 * time.Second, Down: 4 * time.Second, ErrorRate: 0.9, Service: 2 * time.Millisecond}},
	}
}

// SimOutlierConfig is Envoy's outlier detection scaled down to a 30 s run:
// 1 s intervals, 2 s base ejection, at most 2 of 6 backends out. It has all
// three checks: failures in a row, failure percentage and success rate.
func SimOutlierConfig() lb.OutlierConfig {
	return lb.OutlierConfig{
		Consecutive5xx:                 5,
		Interval:                       time.Second,
		BaseEjectionTime:               2 * time.Second,
		MaxEjectionTime:                20 * time.Second,
		MaxEjectionPercent:             34,
		SuccessRateMinimumHosts:        5,
		SuccessRateRequestVolume:       20,
		SuccessRateStdevFactor:         1.9,
		FailurePercentageThreshold:     50,
		FailurePercentageMinimumHosts:  3,
		FailurePercentageRequestVolume: 20,
	}
}

// StrategyComparison is the main load-test table: the same workload under
// round robin, least connections, P2C and P2C with outlier ejection, once
// with the two absolute checks (failures in a row, failure percentage) and
// once with the success-rate check on top. The last row is there as a
// warning: a normal backend gets about 150 requests per interval and fails 1
// in 1,000, so in most intervals the normal backends have no error at all,
// and one that has a single error is a "statistical outlier" and is ejected.
func StrategyComparison() []Config {
	withRate := SimOutlierConfig()
	oc := withRate
	oc.SuccessRateStdevFactor = 0
	mk := func(name, strategy string, outlier *lb.OutlierConfig) Config {
		return Config{Name: name, Strategy: strategy, Outlier: outlier, MaxAttempts: 1,
			Rate: 700, Duration: 30 * time.Second, Timeout: time.Second, Seed: 2026, Backends: HeterogeneousPool()}
	}
	return []Config{
		mk("round robin", "round-robin", nil),
		mk("least connections", "least-connections", nil),
		mk("P2C", "p2c", nil),
		mk("P2C + outlier ejection", "p2c", &oc),
		mk("P2C + ejection + success rate", "p2c", &withRate),
	}
}

// RetryComparison shows when retries help (one dead backend) and when they
// only multiply load (overload), with and without a 20% retry budget.
func RetryComparison() []Config {
	normal := func(n string, queue int) BackendModel {
		return BackendModel{Name: n, Workers: 4, MeanService: 20 * time.Millisecond, ErrorRate: 0.001, QueueLimit: queue}
	}
	outage := []BackendModel{normal("n1", 0), normal("n2", 0), normal("n3", 0), normal("n4", 0), {Name: "dead", HardDown: true}}
	overload := []BackendModel{normal("n1", 16), normal("n2", 16), normal("n3", 16), normal("n4", 16)}
	mk := func(name string, pool []BackendModel, rate float64, attempts int, budget float64) Config {
		return Config{Name: name, Strategy: "round-robin", MaxAttempts: attempts, RetryBudget: budget, RetryMinPerSecond: 5,
			Rate: rate, Duration: 20 * time.Second, Timeout: time.Second, Seed: 7, Backends: pool}
	}
	return []Config{
		mk("1 of 5 dead, no retries", outage, 500, 1, 0),
		mk("1 of 5 dead, 3 attempts, no budget", outage, 500, 3, 0),
		mk("1 of 5 dead, 3 attempts, 20% budget", outage, 500, 3, 0.2),
		mk("1.4x overload, no retries", overload, 1100, 1, 0),
		mk("1.4x overload, 3 attempts, no budget", overload, 1100, 3, 0),
		mk("1.4x overload, 3 attempts, 20% budget", overload, 1100, 3, 0.2),
	}
}

// RunAll runs every configuration in order.
func RunAll(cfgs []Config) []Result {
	out := make([]Result, len(cfgs))
	for i, c := range cfgs {
		out[i] = Run(c)
	}
	return out
}

// Table formats results as a fixed-width text table.
func Table(results []Result, withRetries bool) string {
	s := fmt.Sprintf("%-40s %9s %8s %9s %8s %8s %8s", "configuration", "requests", "errors", "goodput/s", "p50 ms", "p95 ms", "p99 ms")
	if withRetries {
		s += fmt.Sprintf(" %9s %8s", "tries/req", "denied")
	} else {
		s += fmt.Sprintf(" %9s", "ejections")
	}
	s += "\n"
	for _, r := range results {
		s += fmt.Sprintf("%-40s %9d %7.2f%% %9.1f %8.1f %8.1f %8.1f", r.Name, r.Requests, r.ErrorRatePct, r.GoodputRPS, r.P50Ms, r.P95Ms, r.P99Ms)
		if withRetries {
			s += fmt.Sprintf(" %9.3f %8d", r.Amplification, r.RetriesDenied)
		} else {
			s += fmt.Sprintf(" %9d", r.Ejections)
		}
		s += "\n"
	}
	return s
}
