// Package sim is the deterministic half of make load-test: a discrete-event
// simulation on a virtual clock that drives the real shedding.Core,
// Throttle and RetryBudget with a modelled workload. Clients send Poisson
// traffic with a mix of request classes and tenants, time out after 1 s,
// and retry; servers have a fixed number of workers and a shedding
// strategy; an optional load balancer spreads attempts over several nodes,
// with readiness probes, restarts and an autoscaler.
//
// The same seed gives the same numbers on every run, so the results are
// written to golden files and checked by a regression test.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"container/heap"
	"math"
	"math/rand/v2"
	"sort"
	"time"

	ls "tutorials/system-design/scalability/load-shedding"
)

// CostUnit is the mean service time of cost 1 in the simulation.
const CostUnit = 10 * time.Millisecond

// Kind is one type of request in the workload mix.
type Kind struct {
	Name  string   `json:"name"`
	Class ls.Class `json:"-"`
	Cost  float64  `json:"cost"`
	Share float64  `json:"share"`
}

// Mix is the default workload: 10% checkout (critical, 20 ms), 60% browse
// (10 ms), 10% search (expensive, 60 ms), 20% prefetch (background, 10 ms).
// The mean service time is 16 ms, so 16 workers serve 1,000 requests/s.
var Mix = []Kind{
	{"checkout", ls.Critical, 2, 0.10},
	{"browse", ls.Normal, 1, 0.60},
	{"search", ls.Normal, 6, 0.10},
	{"prefetch", ls.Background, 1, 0.20},
}

// MeanCost is the average cost of the default mix.
func MeanCost(mix []Kind) float64 {
	m := 0.0
	for _, k := range mix {
		m += k.Cost * k.Share
	}
	return m
}

// Tenant is one customer of a multi-tenant API.
type Tenant struct {
	Name  string  `json:"name"`
	Share float64 `json:"share"`
}

// Phase sets the arrival rate from At on.
type Phase struct {
	At   time.Duration
	Rate float64 // logical requests per second
}

// ClientConfig is how every client behaves.
type ClientConfig struct {
	Timeout     time.Duration // per attempt; sent as the deadline
	MaxRetries  int
	Backoff     time.Duration // first retry after about this long, doubling, +-50% jitter
	BudgetRatio float64       // > 0: retry budget (tokens per first attempt, max 10)
	ThrottleK   float64       // > 0: adaptive throttling with this K over a 10 s window
	// ThrottlePerClass keeps one throttle per request class, so checkouts
	// that the server keeps accepting are not throttled with the rest.
	ThrottlePerClass bool
}

// NaiveClient retries twice with backoff and has no budget or throttle.
var NaiveClient = ClientConfig{Timeout: time.Second, MaxRetries: 2, Backoff: 50 * time.Millisecond}

// NodeConfig is one server.
type NodeConfig struct {
	Name  string
	Shed  ls.Config
	Speed float64 // 1 = normal; 0.5 = every request takes twice as long
}

// LBPolicy picks a node for each attempt.
type LBPolicy int

// Load-balancing policies.
const (
	RoundRobin LBPolicy = iota
	// LeastLatency is power of two choices on an EWMA of response time,
	// with a fast 503 counted at its (tiny) latency: a shedding node looks
	// like the fastest one.
	LeastLatency
	// LeastLatencyPenalty counts every 503 as a 1 s response.
	LeastLatencyPenalty
)

func (p LBPolicy) String() string {
	return [...]string{"round robin", "least latency", "least latency, 503 = 1 s"}[p]
}

// HealthConfig turns on probes every second.
type HealthConfig struct {
	Readiness       bool          // the balancer skips nodes that report not ready
	MaxEjected      int           // at most this many nodes skipped; more unready means send to all (panic mode)
	ReadyAfter      int           // consecutive good probes before an unready node takes traffic again
	LivenessOnShed  bool          // the bug: overload fails liveness and the node is restarted
	RestartFor      time.Duration // how long a restarted node is gone
	ReadyShedRatio  float64       // not ready when this share was shed in the last second
	FailuresToFail  int           // consecutive bad liveness probes before a restart
	MinProbeSamples int
}

// AutoscaleConfig adds a node when the fleet stays busy.
type AutoscaleConfig struct {
	UtilAbove float64       // mean worker utilisation that counts as hot
	For       int           // consecutive hot seconds before scaling out
	Delay     time.Duration // provisioning: time until the new node is ready
	MaxNodes  int
	Template  NodeConfig
}

// Config is one simulation run.
type Config struct {
	Name     string
	Strategy string
	Seed     uint64
	Phases   []Phase
	Mix      []Kind
	Tenants  []Tenant
	Client   ClientConfig
	Nodes    []NodeConfig
	LB       LBPolicy
	Health   *HealthConfig
	Scale    *AutoscaleConfig
	// Arrivals stop at ArrivalsUntil; requests created in [MeasureFrom,
	// MeasureTo) are measured; the run ends at End.
	ArrivalsUntil, MeasureFrom, MeasureTo, End time.Duration
	Timeline                                   bool
}

// Capacity is the requests per second the nodes can serve with this mix.
func (c Config) Capacity() float64 {
	total := 0.0
	for _, n := range c.Nodes {
		total += float64(n.Shed.Workers) * n.speed() / (MeanCost(c.mix()) * CostUnit.Seconds())
	}
	return total
}

func (n NodeConfig) speed() float64 {
	if n.Speed <= 0 {
		return 1
	}
	return n.Speed
}

func (c Config) mix() []Kind {
	if len(c.Mix) == 0 {
		return Mix
	}
	return c.Mix
}

// Second is one second of a timeline.
type Second struct {
	T          int     `json:"t"`
	OfferedRPS int     `json:"offered_rps"`   // new logical requests
	AttemptRPS int     `json:"attempt_rps"`   // attempts reaching the servers
	GoodputRPS int     `json:"goodput_rps"`   // requests answered 200 in time
	ShedRPS    int     `json:"shed_rps"`      // attempts answered 503
	Queued     int     `json:"queued"`        // queue length at the end of the second
	WastedPct  float64 `json:"wasted_pct"`    // worker time on answers nobody waited for
	Nodes      int     `json:"nodes"`         // nodes up and ready to serve
	QueueWaitP float64 `json:"queue_wait_ms"` // mean queue wait of requests started this second
}

// Result is what one run measured.
type Result struct {
	Name               string             `json:"name"`
	Strategy           string             `json:"strategy,omitempty"`
	Load               float64            `json:"load"`
	Requests           int                `json:"requests"`
	GoodputRPS         float64            `json:"goodput_rps"`
	SuccessPct         float64            `json:"success_pct"`
	CriticalSuccessPct float64            `json:"critical_success_pct"`
	ClassSuccessPct    map[string]float64 `json:"class_success_pct"`
	TenantSuccessPct   map[string]float64 `json:"tenant_success_pct,omitempty"`
	P50Ms              float64            `json:"p50_ms"`
	P95Ms              float64            `json:"p95_ms"`
	P99Ms              float64            `json:"p99_ms"`
	WastedWorkPct      float64            `json:"wasted_work_pct"`
	AttemptRPS         float64            `json:"attempt_rps"`
	RetryPct           float64            `json:"retry_pct"`
	ThrottledPct       float64            `json:"throttled_pct"`
	ShedPct            float64            `json:"shed_pct"`
	ShedByReason       map[string]int     `json:"shed_by_reason"`
	WorkGoodput        float64            `json:"work_goodput_units_per_s"`
	NodeAttemptPct     map[string]float64 `json:"node_attempt_pct,omitempty"`
	NodeShedPct        map[string]float64 `json:"node_shed_pct,omitempty"`
	Restarts           int                `json:"restarts,omitempty"`
	ScaleOuts          []float64          `json:"scale_out_ready_at_s,omitempty"`
	Timeline           []Second           `json:"timeline,omitempty"`
}

// ---------------------------------------------------------------------------
// the engine

type evKind int

const (
	evArrival evKind = iota
	evSend
	evDone
	evTimeout
	evProbe
	evScale
	evNodeUp
	evSample
)

type event struct {
	at   time.Duration
	seq  uint64
	kind evKind
	att  *attempt
	lr   *logical
	n    *node
	gen  int
	dur  time.Duration
}

type eventHeap []*event

func (h eventHeap) Len() int { return len(h) }
func (h eventHeap) Less(i, j int) bool {
	if h[i].at != h[j].at {
		return h[i].at < h[j].at
	}
	return h[i].seq < h[j].seq
}
func (h eventHeap) Swap(i, j int) { h[i], h[j] = h[j], h[i] }
func (h *eventHeap) Push(x any)   { *h = append(*h, x.(*event)) }
func (h *eventHeap) Pop() any {
	old := *h
	e := old[len(old)-1]
	old[len(old)-1] = nil
	*h = old[:len(old)-1]
	return e
}

type logical struct {
	kind     *Kind
	tenant   string
	created  time.Duration
	attempts int
	done, ok bool
	measured bool
}

type attempt struct {
	lr       *logical
	n        int
	sent     time.Duration
	node     *node
	gen      int
	req      ls.Request
	answered bool
	gaveUp   bool
	started  time.Duration
}

type node struct {
	name       string
	cfg        NodeConfig
	core       *ls.Core
	up         bool
	gen        int
	ewma       float64
	ready      bool
	probeOK    int
	probeShed  int
	badProbes  int
	goodProbes int
	restarts   int
	busy       time.Duration // worker time completed since the last autoscale check
	members    map[*attempt]bool
	attempts   int
	shed       int
	queueWaits float64
	started    int
}

type engine struct {
	cfg      Config
	now      time.Duration
	seq      uint64
	events   eventHeap
	nodes    []*node
	rngArr   *rand.Rand
	rngMix   *rand.Rand
	rngSvc   *rand.Rand
	rngBack  *rand.Rand
	rngLB    *rand.Rand
	rr       int
	clock    *ls.ManualClock
	throttle map[ls.Class]*ls.Throttle
	budget   *ls.RetryBudget
	pending  int
	hot      int

	// measurement
	reqs                  []*logical
	latencies             []float64
	attemptsMeasured      int
	retriesMeasured       int
	shedMeasured          int
	throttled             int
	shedByReason          map[string]int
	workTotal, workWasted time.Duration
	workUnitsOK           float64
	scaleOuts             []float64
	timeline              []Second
	secWork, secWasted    time.Duration
}

func (e *engine) at(d time.Duration) time.Time { return ls.Epoch.Add(d) }

func (e *engine) push(ev *event) {
	e.seq++
	ev.seq = e.seq
	heap.Push(&e.events, ev)
}

func newRNG(seed, stream uint64) *rand.Rand {
	return rand.New(rand.NewPCG(seed, stream*0x9e3779b97f4a7c15+1))
}

func (e *engine) addNode(cfg NodeConfig) *node {
	n := &node{name: cfg.Name, cfg: cfg, core: ls.MustCore(cfg.Shed), up: true, ready: true, members: map[*attempt]bool{}}
	if n.name == "" {
		n.name = string(rune('A' + len(e.nodes)))
	}
	e.nodes = append(e.nodes, n)
	return n
}

// Run executes one simulation.
func Run(cfg Config) Result {
	if cfg.Seed == 0 {
		cfg.Seed = 1
	}
	e := &engine{cfg: cfg, shedByReason: map[string]int{},
		rngArr: newRNG(cfg.Seed, 1), rngMix: newRNG(cfg.Seed, 2), rngSvc: newRNG(cfg.Seed, 3),
		rngBack: newRNG(cfg.Seed, 4), rngLB: newRNG(cfg.Seed, 5), clock: ls.NewManualClock(ls.Epoch)}
	for _, n := range cfg.Nodes {
		e.addNode(n)
	}
	if cfg.Client.ThrottleK > 0 {
		e.throttle = map[ls.Class]*ls.Throttle{}
		shared := ls.NewThrottle(cfg.Client.ThrottleK, 10*time.Second, 10, e.clock, cfg.Seed)
		for _, c := range ls.Classes {
			e.throttle[c] = shared
			if cfg.Client.ThrottlePerClass {
				e.throttle[c] = ls.NewThrottle(cfg.Client.ThrottleK, 10*time.Second, 10, e.clock, cfg.Seed+uint64(c)+1)
			}
		}
	}
	if cfg.Client.BudgetRatio > 0 {
		e.budget = ls.NewRetryBudget(cfg.Client.BudgetRatio, 10)
	}
	if cfg.Timeline {
		e.timeline = make([]Second, int(cfg.End/time.Second)+1)
		for i := range e.timeline {
			e.timeline[i].T = i
		}
		e.push(&event{at: time.Second, kind: evSample})
	}
	if cfg.Health != nil {
		e.push(&event{at: time.Second, kind: evProbe})
	}
	if cfg.Scale != nil {
		e.push(&event{at: time.Second, kind: evScale})
	}
	e.scheduleArrival()
	for e.events.Len() > 0 {
		ev := heap.Pop(&e.events).(*event)
		if ev.at > cfg.End {
			break
		}
		e.now = ev.at
		e.clock.Set(e.at(e.now))
		switch ev.kind {
		case evArrival:
			e.arrival()
		case evSend:
			e.send(ev.lr)
		case evDone:
			e.done(ev)
		case evTimeout:
			e.timeout(ev.att)
		case evProbe:
			e.probe()
		case evScale:
			e.scale()
		case evNodeUp:
			ev.n.up, ev.n.ready, ev.n.badProbes = true, true, 0
			if e.cfg.Scale != nil && e.pending > 0 && ev.n.restarts == 0 {
				e.pending--
				e.scaleOuts = append(e.scaleOuts, ev.at.Seconds())
			}
		case evSample:
			e.sample()
		}
	}
	return e.result()
}

func (e *engine) rate(t time.Duration) float64 {
	r := 0.0
	for _, p := range e.cfg.Phases {
		if t >= p.At {
			r = p.Rate
		}
	}
	return r
}

func (e *engine) scheduleArrival() {
	r := e.rate(e.now)
	if r <= 0 {
		return
	}
	gap := time.Duration(e.rngArr.ExpFloat64() / r * float64(time.Second))
	if gap < time.Microsecond {
		gap = time.Microsecond
	}
	if e.now+gap >= e.cfg.ArrivalsUntil {
		return
	}
	e.push(&event{at: e.now + gap, kind: evArrival})
}

func (e *engine) pickKind() *Kind {
	mix := e.cfg.mix()
	x := e.rngMix.Float64()
	for i := range mix {
		x -= mix[i].Share
		if x < 0 {
			return &mix[i]
		}
	}
	return &mix[len(mix)-1]
}

func (e *engine) pickTenant() string {
	if len(e.cfg.Tenants) == 0 {
		return "t0"
	}
	x := e.rngMix.Float64()
	for _, t := range e.cfg.Tenants {
		x -= t.Share
		if x < 0 {
			return t.Name
		}
	}
	return e.cfg.Tenants[len(e.cfg.Tenants)-1].Name
}

func (e *engine) measuring(t time.Duration) bool {
	return t >= e.cfg.MeasureFrom && t < e.cfg.MeasureTo
}

func (e *engine) sec() *Second {
	if e.timeline == nil {
		return nil
	}
	i := int(e.now / time.Second)
	if i >= len(e.timeline) {
		i = len(e.timeline) - 1
	}
	return &e.timeline[i]
}

func (e *engine) arrival() {
	lr := &logical{kind: e.pickKind(), tenant: e.pickTenant(), created: e.now}
	lr.measured = e.measuring(e.now)
	if lr.measured {
		e.reqs = append(e.reqs, lr)
	}
	if s := e.sec(); s != nil {
		s.OfferedRPS++
	}
	if e.budget != nil {
		e.budget.OnFirstAttempt()
	}
	e.scheduleArrival()
	e.send(lr)
}

func (e *engine) pickNode() *node {
	var cands, up []*node
	for _, n := range e.nodes {
		if !n.up {
			continue
		}
		up = append(up, n)
		if e.cfg.Health == nil || !e.cfg.Health.Readiness || n.ready {
			cands = append(cands, n)
		}
	}
	if h := e.cfg.Health; h != nil && h.Readiness && len(up)-len(cands) > h.MaxEjected {
		cands = up // too many unready: send to all (panic mode), never to too few
	}
	switch len(cands) {
	case 0:
		return nil
	case 1:
		return cands[0]
	}
	if e.cfg.LB == RoundRobin {
		e.rr++
		return cands[e.rr%len(cands)]
	}
	i := e.rngLB.IntN(len(cands))
	j := e.rngLB.IntN(len(cands) - 1)
	if j >= i {
		j++
	}
	if cands[j].ewma < cands[i].ewma {
		return cands[j]
	}
	return cands[i]
}

func (e *engine) send(lr *logical) {
	if lr.done {
		return
	}
	cls := ls.ClassForAttempt(lr.kind.Class, lr.attempts+1)
	if e.throttle != nil && !e.throttle[cls].Allow() {
		lr.done = true
		if lr.measured {
			e.throttled++
		}
		return
	}
	lr.attempts++
	att := &attempt{lr: lr, n: lr.attempts, sent: e.now}
	att.req = ls.Request{Class: cls, Tenant: lr.tenant, Cost: lr.kind.Cost,
		Deadline: e.at(e.now + e.cfg.Client.Timeout), Meta: att}
	if lr.measured {
		e.attemptsMeasured++
		if att.n > 1 {
			e.retriesMeasured++
		}
	}
	n := e.pickNode()
	if n == nil {
		e.respond(att, 0, "")
		return
	}
	att.node, att.gen = n, n.gen
	n.attempts++
	if s := e.sec(); s != nil {
		s.AttemptRPS++
	}
	e.push(&event{at: e.now + e.cfg.Client.Timeout, kind: evTimeout, att: att})
	a := n.core.Arrive(&att.req, e.at(e.now))
	e.dropped(n, a.Dropped)
	switch a.Decision {
	case ls.Admitted:
		n.members[att] = true
		e.start(n, att)
	case ls.Queued:
		n.members[att] = true
	case ls.Rejected:
		e.respond(att, 503, a.Reason)
	}
}

func (e *engine) dropped(n *node, ds []ls.Drop) {
	for _, d := range ds {
		att := d.Req.Meta.(*attempt)
		delete(n.members, att)
		e.respond(att, 503, d.Reason)
	}
}

func (e *engine) start(n *node, att *attempt) {
	att.started = e.now
	jitter := 0.5 + e.rngSvc.Float64()
	d := time.Duration(att.req.Cost * float64(CostUnit) * jitter / n.cfg.speed())
	wait := (e.now - att.sent).Seconds() * 1000
	n.queueWaits += wait
	n.started++
	if s := e.sec(); s != nil {
		s.QueueWaitP += wait // summed here, divided in sample()
	}
	e.push(&event{at: e.now + d, kind: evDone, att: att, n: n, gen: n.gen, dur: d})
}

func (e *engine) done(ev *event) {
	n, att := ev.n, ev.att
	if n.gen != ev.gen {
		return // the node restarted; this attempt was already answered with a reset
	}
	delete(n.members, att)
	n.busy += ev.dur
	if e.now >= e.cfg.MeasureFrom {
		e.workTotal += ev.dur
		if att.gaveUp {
			e.workWasted += ev.dur
		}
	}
	if e.timeline != nil {
		e.secWork += ev.dur
		if att.gaveUp {
			e.secWasted += ev.dur
		}
	}
	e.respond(att, 200, "")
	next, ds := n.core.Release(&att.req, e.at(e.now))
	e.dropped(n, ds)
	if next != nil {
		e.start(n, next.Meta.(*attempt))
	}
}

func (e *engine) respond(att *attempt, status int, reason ls.Reason) {
	if n := att.node; n != nil {
		lat := (e.now - att.sent).Seconds() * 1000
		if status != 200 && e.cfg.LB == LeastLatencyPenalty {
			lat = 1000
		}
		n.ewma += 0.1 * (lat - n.ewma)
		if status == 200 {
			n.probeOK++
		} else {
			n.probeShed++
			n.shed++
		}
	}
	if status == 503 {
		if att.lr.measured {
			e.shedMeasured++
			e.shedByReason[string(reason)]++
		}
		if s := e.sec(); s != nil {
			s.ShedRPS++
		}
	}
	if att.gaveUp || att.answered {
		return
	}
	att.answered = true
	lr := att.lr
	if status == 200 {
		lr.done, lr.ok = true, true
		if e.throttle != nil {
			e.throttle[att.req.Class].Done(true)
		}
		if lr.measured {
			e.latencies = append(e.latencies, (e.now-lr.created).Seconds()*1000)
			e.workUnitsOK += lr.kind.Cost
		}
		if s := e.sec(); s != nil {
			s.GoodputRPS++
		}
		return
	}
	if e.throttle != nil {
		e.throttle[att.req.Class].Done(false)
	}
	e.retry(lr)
}

func (e *engine) timeout(att *attempt) {
	if att.answered || att.gaveUp {
		return
	}
	att.gaveUp = true
	if e.throttle != nil {
		e.throttle[att.req.Class].Done(false)
	}
	e.retry(att.lr)
}

func (e *engine) retry(lr *logical) {
	if lr.done {
		return
	}
	if lr.attempts > e.cfg.Client.MaxRetries {
		lr.done = true
		return
	}
	if e.budget != nil && !e.budget.TryRetry() {
		lr.done = true
		return
	}
	back := time.Duration(float64(e.cfg.Client.Backoff<<(lr.attempts-1)) * (0.5 + e.rngBack.Float64()))
	e.push(&event{at: e.now + back, kind: evSend, lr: lr})
}

func (e *engine) probe() {
	h := e.cfg.Health
	for _, n := range e.nodes {
		if !n.up {
			continue
		}
		total := n.probeOK + n.probeShed
		bad := total >= h.MinProbeSamples && float64(n.probeShed) >= h.ReadyShedRatio*float64(total)
		n.probeOK, n.probeShed = 0, 0
		if bad {
			n.badProbes++
			n.goodProbes = 0
			n.ready = false
		} else {
			n.badProbes = 0
			n.goodProbes++
			if n.goodProbes >= max(1, h.ReadyAfter) {
				n.ready = true
			}
		}
		if h.LivenessOnShed && n.badProbes >= h.FailuresToFail {
			e.restart(n)
		}
	}
	e.push(&event{at: e.now + time.Second, kind: evProbe})
}

// restart kills a node: everything queued or in service gets a connection
// reset, and the node is gone for RestartFor.
func (e *engine) restart(n *node) {
	n.up, n.ready = false, false
	n.restarts++
	n.gen++
	members := make([]*attempt, 0, len(n.members))
	for att := range n.members {
		members = append(members, att)
	}
	sort.Slice(members, func(i, j int) bool {
		return members[i].sent < members[j].sent || (members[i].sent == members[j].sent && members[i].lr.created < members[j].lr.created)
	})
	n.members = map[*attempt]bool{}
	n.core = ls.MustCore(n.cfg.Shed)
	for _, att := range members {
		e.respond(att, 0, "")
	}
	e.push(&event{at: e.now + e.cfg.Health.RestartFor, kind: evNodeUp, n: n})
}

func (e *engine) scale() {
	s := e.cfg.Scale
	var busy time.Duration
	workers := 0
	for _, n := range e.nodes {
		if n.up {
			busy += n.busy
			workers += n.cfg.Shed.Workers
		}
		n.busy = 0
	}
	util := 0.0
	if workers > 0 {
		util = busy.Seconds() / float64(workers)
	}
	if util > s.UtilAbove {
		e.hot++
	} else {
		e.hot = 0
	}
	if e.hot >= s.For && e.pending == 0 && len(e.nodes) < s.MaxNodes {
		n := e.addNode(s.Template)
		n.up, n.ready = false, false
		e.pending++
		e.hot = 0
		e.push(&event{at: e.now + s.Delay, kind: evNodeUp, n: n})
	}
	e.push(&event{at: e.now + time.Second, kind: evScale})
}

func (e *engine) sample() {
	i := int(e.now/time.Second) - 1
	if i >= 0 && i < len(e.timeline) {
		s := &e.timeline[i]
		for _, n := range e.nodes {
			if n.up {
				s.Queued += n.core.Queued()
				s.Nodes++
			}
		}
		if e.secWork > 0 {
			s.WastedPct = round(100 * e.secWasted.Seconds() / e.secWork.Seconds())
		}
		started := 0
		for _, n := range e.nodes {
			started += n.started
			n.started = 0
		}
		if started > 0 {
			s.QueueWaitP = round(s.QueueWaitP / float64(started))
		} else {
			s.QueueWaitP = 0
		}
		e.secWork, e.secWasted = 0, 0
	}
	e.push(&event{at: e.now + time.Second, kind: evSample})
}

func (e *engine) result() Result {
	cfg := e.cfg
	r := Result{Name: cfg.Name, Strategy: cfg.Strategy, ShedByReason: e.shedByReason, ClassSuccessPct: map[string]float64{}}
	window := (cfg.MeasureTo - cfg.MeasureFrom).Seconds()
	if c := cfg.Capacity(); c > 0 {
		r.Load = round(cfg.rateAt(cfg.MeasureFrom) / c)
	}
	byClass := map[string][2]int{}
	byTenant := map[string][2]int{}
	ok := 0
	for _, lr := range e.reqs {
		c := lr.kind.Class.String()
		v := byClass[c]
		t := byTenant[lr.tenant]
		v[1]++
		t[1]++
		if lr.ok {
			ok++
			v[0]++
			t[0]++
		}
		byClass[c] = v
		byTenant[lr.tenant] = t
	}
	r.Requests = len(e.reqs)
	r.GoodputRPS = round(float64(ok) / window)
	r.SuccessPct = pct(ok, len(e.reqs))
	for c, v := range byClass {
		r.ClassSuccessPct[c] = pct(v[0], v[1])
	}
	r.CriticalSuccessPct = r.ClassSuccessPct[ls.Critical.String()]
	if len(cfg.Tenants) > 0 {
		r.TenantSuccessPct = map[string]float64{}
		for t, v := range byTenant {
			r.TenantSuccessPct[t] = pct(v[0], v[1])
		}
	}
	r.P50Ms = round(ls.Percentile(e.latencies, 50))
	r.P95Ms = round(ls.Percentile(e.latencies, 95))
	r.P99Ms = round(ls.Percentile(e.latencies, 99))
	if e.workTotal > 0 {
		r.WastedWorkPct = round(100 * e.workWasted.Seconds() / e.workTotal.Seconds())
	}
	r.AttemptRPS = round(float64(e.attemptsMeasured) / window)
	r.RetryPct = pct(e.retriesMeasured, e.attemptsMeasured)
	r.ThrottledPct = pct(e.throttled, len(e.reqs))
	r.ShedPct = pct(e.shedMeasured, e.attemptsMeasured)
	r.WorkGoodput = round(e.workUnitsOK / window)
	if len(e.nodes) > 1 {
		r.NodeAttemptPct, r.NodeShedPct = map[string]float64{}, map[string]float64{}
		total := 0
		for _, n := range e.nodes {
			total += n.attempts
		}
		for _, n := range e.nodes {
			r.NodeAttemptPct[n.name] = pct(n.attempts, total)
			r.NodeShedPct[n.name] = pct(n.shed, n.attempts)
			r.Restarts += n.restarts
		}
	}
	r.ScaleOuts = e.scaleOuts
	r.Timeline = e.timeline
	return r
}

func (c Config) rateAt(t time.Duration) float64 {
	r := 0.0
	for _, p := range c.Phases {
		if t >= p.At {
			r = p.Rate
		}
	}
	return r
}

func round(v float64) float64 {
	if math.IsNaN(v) || math.IsInf(v, 0) {
		return 0
	}
	return math.Round(v*100) / 100
}

func pct(a, b int) float64 {
	if b == 0 {
		return 0
	}
	return round(100 * float64(a) / float64(b))
}
