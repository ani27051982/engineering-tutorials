// Package sim holds the deterministic, virtual-clock simulations behind
// make load-test and the golden files, plus the short real HTTP run.
//
// The outage simulation: many clients send requests to one server with a
// fixed capacity; the server goes down for 10 s, then comes back with cold
// caches. Each client uses the real retry.Policy (backoff, deadline, budget)
// to decide when to retry, on a virtual clock, so the numbers are the same
// on every run and every machine.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"container/heap"
	"math"
	"sort"
	"time"

	retry "tutorials/system-design/patterns/retry-backoff"
)

// OutageConfig describes one run.
type OutageConfig struct {
	Name          string
	Clients       int     // client processes, each with its own policy and budget
	RatePerClient float64 // new requests per second per client (Poisson)
	Capacity      float64 // work units per second the server can do
	Slot          time.Duration
	// RejectCost is the work a 503 costs the server (accepting the
	// connection, parsing, logging), as a share of serving a request.
	RejectCost float64
	Duration   time.Duration // new requests arrive during [0, Duration)
	DownAt     time.Duration // the server stops answering (connection refused)
	UpAt       time.Duration // and comes back...
	WarmUp     time.Duration // ...with capacity ramping from WarmFloor to 100% over WarmUp
	WarmFloor  float64
	// Service time of a served request: ServiceMin plus an exponential with
	// mean ServiceExtra.
	ServiceMin, ServiceExtra time.Duration
	Deadline                 time.Duration // overall deadline per request
	NewPolicy                func(client int) *retry.Policy
	Seed                     uint64
}

// DefaultOutage is the workload of make load-test: 50 clients x 12 req/s =
// 600 req/s against a server that can do 1,000 units/s (60% busy), down
// from 10 s to 20 s, back with 20% capacity rising to 100% over 5 s.
func DefaultOutage(name string, newPolicy func(client int) *retry.Policy) OutageConfig {
	return OutageConfig{
		Name: name, Clients: 50, RatePerClient: 12, Capacity: 1000, Slot: 50 * time.Millisecond,
		RejectCost: 0.2, Duration: 60 * time.Second, DownAt: 10 * time.Second, UpAt: 20 * time.Second,
		WarmUp: 5 * time.Second, WarmFloor: 0.2, ServiceMin: 10 * time.Millisecond, ServiceExtra: 10 * time.Millisecond,
		Deadline: 15 * time.Second, NewPolicy: newPolicy, Seed: 7,
	}
}

// OutageResult is what one run measured.
type OutageResult struct {
	Name               string         `json:"name"`
	Requests           int            `json:"requests"`
	Succeeded          int            `json:"succeeded"`
	SuccessPct         float64        `json:"success_pct"`
	Attempts           int            `json:"attempts"`
	AttemptsPerRequest float64        `json:"attempts_per_request"`
	PeakLoadX          float64        `json:"peak_load_x"`  // busiest second / normal load
	PeakSecond         int            `json:"peak_second"`  // which second that was
	RecoveryS          float64        `json:"recovery_s"`   // seconds from UpAt until under 1% of attempts get an overload 503, for good
	Recovered          bool           `json:"recovered"`    // false: still overloaded when new requests stopped
	Overload503        int            `json:"overload_503"` // attempts the server turned away for lack of capacity
	P50Ms              float64        `json:"p50_ms"`       // caller-visible latency of every request, success or not
	P95Ms              float64        `json:"p95_ms"`
	P99Ms              float64        `json:"p99_ms"`
	StopReasons        map[string]int `json:"stop_reasons"`
	LoadPerSecond      []int          `json:"load_per_second"` // attempts arriving at the server in each second
}

type evKind int

const (
	evArrival evKind = iota // a client starts a new request
	evAttempt               // an attempt reaches the server
	evDone                  // the client learns the attempt's result
)

type event struct {
	at     time.Duration
	seq    int
	kind   evKind
	client int
	req    *request
}

type request struct {
	start    time.Duration
	attempt  int
	prev     time.Duration
	verdict  retry.Verdict
	finished bool
}

type queue []event

func (q queue) Len() int { return len(q) }
func (q queue) Less(i, j int) bool {
	if q[i].at != q[j].at {
		return q[i].at < q[j].at
	}
	return q[i].seq < q[j].seq
}
func (q queue) Swap(i, j int)    { q[i], q[j] = q[j], q[i] }
func (q *queue) Push(x any)      { *q = append(*q, x.(event)) }
func (q *queue) Pop() any        { old := *q; e := old[len(old)-1]; *q = old[:len(old)-1]; return e }
func (q *queue) add(e event)     { heap.Push(q, e) }
func (q *queue) next() event     { return heap.Pop(q).(event) }
func (q *queue) empty() bool     { return len(*q) == 0 }
func ms(d time.Duration) float64 { return math.Round(float64(d.Microseconds())/10) / 100 }

// epoch anchors the virtual clock: the policy and the budget see real
// time.Time values, all derived from virtual offsets.
var epoch = time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)

// RunOutage runs one configuration.
func RunOutage(cfg OutageConfig) OutageResult {
	// Separate random streams for arrivals and service times, so every
	// configuration sees exactly the same requests at the same times.
	arrivals, service := retry.NewRand(cfg.Seed), retry.NewRand(cfg.Seed+1)
	policies := make([]*retry.Policy, cfg.Clients)
	for i := range policies {
		policies[i] = cfg.NewPolicy(i)
	}
	var q queue
	seq := 0
	push := func(e event) { seq++; e.seq = seq; q.add(e) }
	// Poisson arrivals per client.
	expo := func(rng retry.Rand, mean float64) time.Duration {
		u := (float64(rng.Int64N(1<<53)) + 0.5) / float64(1<<53)
		return time.Duration(-math.Log(u) * mean * float64(time.Second))
	}
	for c := 0; c < cfg.Clients; c++ {
		push(event{at: expo(arrivals, 1/cfg.RatePerClient), kind: evArrival, client: c})
	}

	res := OutageResult{Name: cfg.Name, StopReasons: map[string]int{}}
	var latencies []float64
	load := map[int]int{}
	overload := map[int]int{}
	// Server slot accounting.
	curSlot, units := int64(-1), 0.0
	slotBudget := func(t time.Duration) float64 {
		f := 1.0
		if t >= cfg.UpAt && t < cfg.UpAt+cfg.WarmUp {
			f = cfg.WarmFloor + (1-cfg.WarmFloor)*float64(t-cfg.UpAt)/float64(cfg.WarmUp)
		}
		return cfg.Capacity * cfg.Slot.Seconds() * f
	}

	for !q.empty() {
		e := q.next()
		switch e.kind {
		case evArrival:
			if e.at >= cfg.Duration {
				continue
			}
			push(event{at: e.at + expo(arrivals, 1/cfg.RatePerClient), kind: evArrival, client: e.client})
			res.Requests++
			if p := policies[e.client]; p.Budget != nil {
				p.Budget.Deposit()
			}
			push(event{at: e.at, kind: evAttempt, client: e.client, req: &request{start: e.at, attempt: 1}})
		case evAttempt:
			res.Attempts++
			sec := int(e.at / time.Second)
			load[sec]++
			r := e.req
			if e.at >= cfg.DownAt && e.at < cfg.UpAt {
				r.verdict = retry.Verdict{Retry: true, Reason: "connection_refused"}
				push(event{at: e.at + time.Millisecond, kind: evDone, client: e.client, req: r})
				continue
			}
			slot := int64(e.at / cfg.Slot)
			if slot != curSlot {
				debt := 0.0
				if slot == curSlot+1 && units < 0 {
					debt = units
				}
				curSlot, units = slot, slotBudget(e.at)+debt
			}
			if units >= 1 {
				units--
				r.verdict = retry.Verdict{Reason: "ok"}
				took := cfg.ServiceMin + expo(service, cfg.ServiceExtra.Seconds())
				push(event{at: e.at + took, kind: evDone, client: e.client, req: r})
			} else {
				units -= cfg.RejectCost
				res.Overload503++
				overload[sec]++
				r.verdict = retry.Verdict{Retry: true, Reason: "status_503"}
				push(event{at: e.at + time.Millisecond, kind: evDone, client: e.client, req: r})
			}
		case evDone:
			r := e.req
			if r.verdict.Reason == "ok" {
				res.Succeeded++
				res.StopReasons[retry.StopOK]++
				latencies = append(latencies, ms(e.at-r.start))
				continue
			}
			p := policies[e.client]
			d := p.Next(r.attempt, r.verdict, r.prev, epoch.Add(e.at), epoch.Add(r.start+cfg.Deadline))
			if !d.Retry {
				res.StopReasons[d.Reason]++
				latencies = append(latencies, ms(e.at-r.start))
				continue
			}
			r.attempt++
			r.prev = d.Delay
			push(event{at: e.at + d.Delay, kind: evAttempt, client: e.client, req: r})
		}
	}

	normal := float64(cfg.Clients) * cfg.RatePerClient
	last := 0
	for s := range load {
		if s > last {
			last = s
		}
	}
	res.LoadPerSecond = make([]int, last+1)
	for s, n := range load {
		res.LoadPerSecond[s] = n
		if x := float64(n) / normal; x > res.PeakLoadX || (x == res.PeakLoadX && s < res.PeakSecond) {
			res.PeakLoadX, res.PeakSecond = x, s
		}
	}
	res.PeakLoadX = round2(res.PeakLoadX)
	// Recovered: from this second on (until new requests stop), the server
	// turns away less than 1% of the attempts it receives.
	up, end := int(cfg.UpAt/time.Second), int(cfg.Duration/time.Second)
	recovered := end
	for s := end - 1; s >= up; s-- {
		if float64(overload[s]) >= 0.01*float64(load[s]) {
			break
		}
		recovered = s
	}
	res.RecoveryS = float64(recovered - up)
	res.Recovered = recovered < end
	res.SuccessPct = round2(100 * float64(res.Succeeded) / float64(res.Requests))
	res.AttemptsPerRequest = round3(float64(res.Attempts) / float64(res.Requests))
	sort.Float64s(latencies)
	res.P50Ms, res.P95Ms, res.P99Ms = pct(latencies, 50), pct(latencies, 95), pct(latencies, 99)
	return res
}

func pct(sorted []float64, p float64) float64 {
	if len(sorted) == 0 {
		return 0
	}
	rank := int(math.Ceil(p / 100 * float64(len(sorted))))
	if rank < 1 {
		rank = 1
	}
	return sorted[rank-1]
}

func round2(v float64) float64 { return math.Round(v*100) / 100 }
func round3(v float64) float64 { return math.Round(v*1000) / 1000 }

// Retry settings shared by the load-test configurations: 6 attempts (one
// try and five retries, within the usual 3 to 5 retries), 250 ms base,
// 5 s cap, 15 s deadline, and a budget of 10% with at most 5 saved tokens.
const (
	OutageAttempts = 6
	OutageBase     = 250 * time.Millisecond
	OutageCap      = 5 * time.Second
)

func seeded(c int) retry.Rand { return retry.NewRand(uint64(1000 + c)) }

func jitterPolicy(attempts int, budget bool) func(int) *retry.Policy {
	return func(c int) *retry.Policy {
		p := &retry.Policy{MaxAttempts: attempts, Backoff: retry.FullJitter{Base: OutageBase, Cap: OutageCap}, Rand: seeded(c)}
		if budget {
			p.Budget = retry.NewBudget(0.1, 5, 0)
		}
		return p
	}
}

// OutagePolicies are the five configurations of the load test.
func OutagePolicies() []OutageConfig {
	return []OutageConfig{
		DefaultOutage("no retries", func(int) *retry.Policy { return &retry.Policy{MaxAttempts: 1} }),
		DefaultOutage("immediate retries", func(int) *retry.Policy {
			return &retry.Policy{MaxAttempts: OutageAttempts, Backoff: retry.Immediate{}}
		}),
		DefaultOutage("exponential, no jitter", func(int) *retry.Policy {
			return &retry.Policy{MaxAttempts: OutageAttempts, Backoff: retry.Capped{Base: OutageBase, Cap: OutageCap}}
		}),
		DefaultOutage("full jitter", jitterPolicy(OutageAttempts, false)),
		DefaultOutage("full jitter + 10% budget", jitterPolicy(OutageAttempts, true)),
	}
}

// MetastablePolicies raise the attempts to 8: without a budget the retry
// load alone keeps the server overloaded after the outage has ended (a
// metastable failure); with the budget nothing changes.
func MetastablePolicies() []OutageConfig {
	return []OutageConfig{
		DefaultOutage("full jitter, 8 attempts", jitterPolicy(8, false)),
		DefaultOutage("full jitter + 10% budget, 8 attempts", jitterPolicy(8, true)),
	}
}

// RunOutages runs every configuration.
func RunOutages(cfgs []OutageConfig) []OutageResult {
	out := make([]OutageResult, len(cfgs))
	for i, c := range cfgs {
		out[i] = RunOutage(c)
	}
	return out
}
