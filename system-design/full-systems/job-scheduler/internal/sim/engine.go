// Package sim drives the real scheduler code (store, scheduler nodes, the
// dispatch queue, the execution record) on a virtual clock: a discrete-event
// simulation of scheduler ticks and worker completions. It powers the
// worked examples, the one-day load test and the due-index measurement,
// and it holds the real-HTTP half of the load test (httprun.go).
//
// Author: Animesh Kumar Dubey
package sim

import (
	"hash/fnv"
	"math"
	"sort"
	"time"

	js "tutorials/system-design/full-systems/job-scheduler"
)

// Hash is FNV-1a with a splitmix finaliser, for deterministic choices.
func Hash(parts ...string) uint64 {
	h := fnv.New64a()
	for _, p := range parts {
		h.Write([]byte(p))
		h.Write([]byte{0})
	}
	x := h.Sum64()
	x ^= x >> 30
	x *= 0xbf58476d1ce4e5b9
	x ^= x >> 27
	x *= 0x94d049bb133111eb
	x ^= x >> 31
	return x
}

// Unit returns a deterministic number in [0, 1) for the parts.
func Unit(parts ...string) float64 { return float64(Hash(parts...)>>11) / float64(1<<53) }

type completion struct {
	at      time.Time
	lease   js.RunLease
	outcome string
	crash   bool
	took    time.Duration
	seq     uint64
}

type completions []completion

func (c completions) less(i, j int) bool {
	if !c[i].at.Equal(c[j].at) {
		return c[i].at.Before(c[j].at)
	}
	return c[i].seq < c[j].seq
}

// a tiny binary heap (container/heap needs an interface; this is shorter)
func (c *completions) push(x completion) {
	*c = append(*c, x)
	h := *c
	i := len(h) - 1
	for i > 0 {
		p := (i - 1) / 2
		if !h.less(i, p) {
			break
		}
		h[i], h[p] = h[p], h[i]
		i = p
	}
}

func (c *completions) pop() completion {
	h := *c
	top := h[0]
	n := len(h) - 1
	h[0] = h[n]
	h = h[:n]
	i := 0
	for {
		l, s := 2*i+1, i
		if l < n && h.less(l, s) {
			s = l
		}
		if r := l + 1; r < n && h.less(r, s) {
			s = r
		}
		if s == i {
			break
		}
		h[i], h[s] = h[s], h[i]
		i = s
	}
	*c = h
	return top
}

// Start is one first start of a run, kept for the reports.
type Start struct {
	Key       string // idempotency key: two starts with one key are a double fire
	JobID     string
	Tenant    string
	Planned   time.Time
	Lateness  time.Duration
	CatchUp   bool
	Step      string
	StartedAt time.Time
}

// Engine is the discrete-event simulator.
type Engine struct {
	Clock   *js.ManualClock
	Store   *js.Store
	Nodes   []*js.Node
	Tick    time.Duration // scheduler tick (default 1 s)
	Workers int

	Duration func(l js.RunLease) time.Duration // run time of an attempt (default 100 ms)
	Fails    func(l js.RunLease) bool          // extra transient failure of an attempt
	Crashes  func(l js.RunLease) bool          // the worker dies after the effect, before the ack
	OnTick   func(now time.Time)               // inject failures; runs every tick, before the nodes tick
	Paused   map[string]bool                   // nodes that do not tick (a stop-the-world pause)
	OnStart  func(s Start)                     // every first start (default: appended to Starts)
	// Trace sees every attempt: event "start", then "ok", "error", "timeout",
	// "cancelled" or "crash" when it ends.
	Trace func(event string, l js.RunLease, now time.Time)
	// Heartbeats makes busy workers heartbeat at every tick, so a cancelled
	// run stops at the next tick (off in the day simulation, where runs
	// are shorter than the visibility timeout).
	Heartbeats bool

	Starts      []Start
	QueuedByMin map[int64]int // queued runs sampled at each minute boundary
	PeakQueued  int
	Attempts    int
	Failures    int
	Timeouts    int
	WorkerCrash int
	BusyTime    time.Duration
	busy        int
	events      completions
	seq         uint64
	nextTick    time.Time
	started     bool
}

func (e *Engine) init() {
	if e.started {
		return
	}
	e.started = true
	if e.Tick <= 0 {
		e.Tick = time.Second
	}
	if e.Duration == nil {
		e.Duration = func(js.RunLease) time.Duration { return 100 * time.Millisecond }
	}
	if e.Paused == nil {
		e.Paused = map[string]bool{}
	}
	if e.QueuedByMin == nil {
		e.QueuedByMin = map[int64]int{}
	}
	e.nextTick = e.Clock.Now()
}

// Busy returns the number of busy workers.
func (e *Engine) Busy() int { return e.busy }

// Run advances the simulation. Scheduler nodes tick until schedUntil; the
// workers keep draining until end or until nothing is left to do.
func (e *Engine) Run(schedUntil, end time.Time) {
	e.init()
	for {
		t := e.nextTick
		if len(e.events) > 0 && e.events[0].at.Before(t) {
			t = e.events[0].at
		}
		if t.After(end) {
			return
		}
		if t.After(schedUntil) && len(e.events) == 0 {
			q, d, r := e.Store.Depths()
			if q == 0 && d == 0 && r == 0 {
				return
			}
		}
		e.Clock.Set(t)
		for len(e.events) > 0 && !e.events[0].at.After(t) {
			e.complete(e.events.pop())
		}
		if !t.Before(e.nextTick) {
			if e.OnTick != nil {
				e.OnTick(t)
			}
			if !t.After(schedUntil) {
				for _, n := range e.Nodes {
					if !e.Paused[n.ID()] {
						n.Tick()
					}
				}
			}
			q, _, _ := e.Store.Depths()
			if q > e.PeakQueued {
				e.PeakQueued = q
			}
			if t.Unix()%60 == 0 {
				e.QueuedByMin[t.Unix()/60] = q
			}
			e.nextTick = e.nextTick.Add(e.Tick)
			if e.Heartbeats {
				e.heartbeat(t)
			}
		}
		e.dispatch(t)
	}
}

func (e *Engine) dispatch(now time.Time) {
	for e.busy < e.Workers {
		l, ok, err := e.Store.LeaseRun("worker")
		if err != nil || !ok {
			return
		}
		e.busy++
		e.Attempts++
		if l.Attempt == 1 {
			s := Start{Key: l.IdemKey, JobID: l.JobID, Tenant: l.Tenant, Planned: l.PlannedAt, Lateness: l.Lateness, CatchUp: l.CatchUp,
				Step: l.Step, StartedAt: now}
			if e.OnStart != nil {
				e.OnStart(s)
			} else {
				e.Starts = append(e.Starts, s)
			}
		}
		if e.Trace != nil {
			e.Trace("start", l, now)
		}
		d := e.Duration(l)
		outcome := js.OutcomeOK
		if l.Work.AlwaysFail || l.Attempt <= l.Work.FailAttempts || (e.Fails != nil && e.Fails(l)) {
			outcome = js.OutcomeError
		}
		if d > l.Timeout {
			d, outcome = l.Timeout, js.OutcomeTimeout
		}
		crash := outcome == js.OutcomeOK && (l.Attempt <= l.Work.CrashAttempts || (e.Crashes != nil && e.Crashes(l)))
		e.seq++
		e.events.push(completion{at: now.Add(d), lease: l, outcome: outcome, crash: crash, took: d, seq: e.seq})
	}
}

// heartbeat extends every busy worker's lease and stops cancelled runs now.
func (e *Engine) heartbeat(now time.Time) {
	old := e.events
	e.events = nil
	for _, c := range old {
		if cancel, err := e.Store.Heartbeat(c.lease.RunID, c.lease.Token); err == nil && cancel && c.outcome != js.OutcomeCancelled {
			c.took -= c.at.Sub(now)
			c.at, c.outcome, c.crash = now, js.OutcomeCancelled, false
		}
		e.events.push(c)
	}
}

func (e *Engine) complete(c completion) {
	e.busy--
	e.BusyTime += c.took
	if e.Trace != nil {
		ev := c.outcome
		if c.crash {
			ev = "crash"
		}
		e.Trace(ev, c.lease, c.at)
	}
	switch c.outcome {
	case js.OutcomeOK:
		_, _ = e.Store.ApplyEffect(c.lease.RunID, c.lease.Token, c.lease.IdemKey, c.lease.Attempt)
		if c.crash {
			e.WorkerCrash++ // no ack: the lease expires after the visibility timeout and the run is redelivered
			return
		}
	case js.OutcomeTimeout:
		e.Timeouts++
	case js.OutcomeCancelled:
	default:
		e.Failures++
	}
	_ = e.Store.Complete(c.lease.RunID, c.lease.Token, c.outcome, "", c.took)
}

// Pcts are latency percentiles in seconds.
type Pcts struct {
	N   int     `json:"n"`
	P50 float64 `json:"p50_s"`
	P95 float64 `json:"p95_s"`
	P99 float64 `json:"p99_s"`
	Max float64 `json:"max_s"`
}

// Percentiles computes nearest-rank percentiles of durations, rounded to ms.
func Percentiles(ds []time.Duration) Pcts {
	if len(ds) == 0 {
		return Pcts{}
	}
	s := append([]time.Duration(nil), ds...)
	sort.Slice(s, func(i, j int) bool { return s[i] < s[j] })
	at := func(p float64) float64 {
		r := int(math.Ceil(p / 100 * float64(len(s))))
		r = max(1, min(r, len(s)))
		return Round3(s[r-1].Seconds())
	}
	return Pcts{N: len(s), P50: at(50), P95: at(95), P99: at(99), Max: Round3(s[len(s)-1].Seconds())}
}

// Round3 rounds to 3 decimals (golden files stay readable and stable).
func Round3(v float64) float64 { return math.Round(v*1000) / 1000 }

// Round1 rounds to 1 decimal.
func Round1(v float64) float64 { return math.Round(v*10) / 10 }
