// Package scenarios holds the deterministic scripts behind the worked
// examples and the regression golden files. cmd/golden writes their output
// to tests/regression/golden, cmd/demo prints it, and the regression tests
// run them again and compare, so the three can never drift apart.
//
// Every scenario runs the real code of the lesson on a virtual clock.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"bytes"
	"context"
	"fmt"
	"math"
	"net/http"
	"net/http/httptest"
	"strconv"
	"time"

	ls "tutorials/system-design/scalability/load-shedding"
	"tutorials/system-design/scalability/load-shedding/internal/sim"
)

// Golden maps a golden-file name (without .json) to the value stored in it.
type Golden map[string]any

// Examples are the worked examples, in README order.
var Examples = []string{"congestive_collapse", "admission_decisions", "client_throttling", "tenant_and_cost",
	"health_vs_readiness", "shed_before_side_effects"}

// All runs every scenario, the simulations included.
func All() Golden {
	g := Golden{
		"congestive_collapse":      CongestiveCollapse(),
		"admission_decisions":      AdmissionDecisions(),
		"client_throttling":        ClientThrottling(),
		"tenant_and_cost":          TenantAndCost(),
		"health_vs_readiness":      HealthVsReadiness(),
		"shed_before_side_effects": ShedBeforeSideEffects(),
	}
	for k, v := range Simulations() {
		g[k] = v
	}
	return g
}

// Simulations runs the load-test simulations.
func Simulations() Golden {
	return Golden{
		"load_test_simulation": map[string]any{
			"workload": "1 node, 16 workers, mix 10% checkout (20 ms) / 60% browse (10 ms) / 10% search (60 ms) / 20% prefetch (10 ms) = 1,000 req/s of capacity; " +
				"Poisson arrivals at 1.5x, 2x and 5x for 20 s, measured from 5 s; 4 equal tenants; clients time out after 1 s and retry twice with 50 ms backoff",
			"results": sim.RunAll(sim.StrategyComparison())},
		"burst_simulation": map[string]any{
			"workload": "same node; 200 ms at 2x then 800 ms at 0.5x, repeated (0.8x on average)",
			"results":  sim.RunAll(sim.BurstComparison())},
		"client_side_simulation": map[string]any{
			"workload": "same node with the max in-flight strategy; 2x and 5x; client retry budget and adaptive throttling (K = 2, 10 s window)",
			"results":  sim.RunAll(sim.ClientComparison())},
		"autoscaling_simulation": map[string]any{
			"workload": "800 req/s, then 2,400 req/s from 10 s; autoscaler adds a node after 5 s above 85% utilisation, ready 30 s later, at most 3 nodes",
			"results":  sim.RunAll(sim.AutoscaleComparison())},
		"partition_simulation": map[string]any{
			"workload": "1 node, 4 shards with 4 database connections each (8 ms per query, 500/s per shard); 1,200 req/s, 50% for shard 0; no retries",
			"results":  sim.RunPartitions(sim.PartitionComparison())},
	}
}

func msOf(d time.Duration) float64 { return math.Round(float64(d)/1e3) / 1e3 }

// ---------------------------------------------------------------------------
// 1. Congestive collapse.

// CongestiveCollapse is the per-second timeline of 2x overload with no
// shedding, next to the same traffic with priority shedding.
func CongestiveCollapse() map[string]any {
	none := sim.Run(sim.Collapse(ls.StrategyNone))
	prio := sim.Run(sim.Collapse(ls.StrategyPriority))
	return map[string]any{
		"workload":    "1 node (1,000 req/s), 800 req/s until 5 s, then 2,000 req/s; clients time out after 1 s and retry twice",
		"no_shedding": none.Timeline,
		"priority":    prio.Timeline,
		"summary": map[string]any{
			"no_shedding_goodput_rps": none.GoodputRPS, "no_shedding_wasted_work_pct": none.WastedWorkPct,
			"priority_goodput_rps": prio.GoodputRPS, "priority_wasted_work_pct": prio.WastedWorkPct,
		},
	}
}

// ---------------------------------------------------------------------------
// 2. Admission decisions, step by step.

// Step is one line of an admission trace.
type Step struct {
	AtMs     float64        `json:"at_ms"`
	Action   string         `json:"action"`
	Decision string         `json:"decision"`
	Reason   string         `json:"reason,omitempty"`
	Dropped  []string       `json:"dropped,omitempty"`
	Started  string         `json:"started,omitempty"`
	Busy     int            `json:"busy"`
	Queue    map[string]int `json:"queue"`
	Standing bool           `json:"standing_queue"`
}

type tracer struct {
	core  *ls.Core
	steps []Step
	reqs  map[string]*ls.Request
}

func (t *tracer) at(ms float64) time.Time {
	return ls.Epoch.Add(time.Duration(ms * float64(time.Millisecond)))
}

func dropNames(ds []ls.Drop) []string {
	var out []string
	for _, d := range ds {
		out = append(out, d.Req.ID+" ("+string(d.Reason)+")")
	}
	return out
}

func (t *tracer) record(ms float64, action string, s Step) {
	snap := t.core.Snapshot(t.at(ms))
	s.AtMs, s.Action, s.Busy, s.Queue, s.Standing = ms, action, snap.Busy, snap.QueuedByClass, snap.Standing
	t.steps = append(t.steps, s)
}

func (t *tracer) arrive(ms float64, id string, class ls.Class, cost float64, deadlineMs float64) {
	r := &ls.Request{ID: id, Class: class, Cost: cost, Tenant: "t1"}
	if deadlineMs > 0 {
		r.Deadline = t.at(deadlineMs)
	}
	t.reqs[id] = r
	a := t.core.Arrive(r, t.at(ms))
	action := fmt.Sprintf("arrive %s (%s, cost %g", id, class, cost)
	if deadlineMs > 0 {
		action += fmt.Sprintf(", deadline %g ms", deadlineMs)
	}
	t.record(ms, action+")", Step{Decision: a.Decision.String(), Reason: string(a.Reason), Dropped: dropNames(a.Dropped)})
}

func (t *tracer) release(ms float64, id string) {
	next, ds := t.core.Release(t.reqs[id], t.at(ms))
	s := Step{Decision: "released", Dropped: dropNames(ds)}
	if next != nil {
		s.Started = next.ID
	}
	t.record(ms, "finish "+id, s)
}

// AdmissionDecisions traces two small Cores: one with priority classes,
// class budgets, eviction, deadlines and CoDel queue timeouts, and one that
// shows adaptive LIFO.
func AdmissionDecisions() map[string]any {
	cfg := ls.Config{Workers: 2, MaxQueue: 3, Deadlines: true, CostUnit: 10 * time.Millisecond, CoDel: true,
		Target: ls.PresetTarget, Interval: ls.PresetInterval, Priority: true}
	t := &tracer{core: ls.MustCore(cfg), reqs: map[string]*ls.Request{}}
	t.arrive(0, "checkout-1", ls.Critical, 2, 0)
	t.arrive(0, "browse-1", ls.Normal, 1, 0)
	t.arrive(1, "prefetch-1", ls.Background, 1, 0)
	t.arrive(2, "browse-retry-1", ls.Retry, 1, 0)
	t.arrive(3, "browse-2", ls.Normal, 1, 0)
	t.arrive(4, "search-1", ls.Normal, 6, 0)
	t.arrive(5, "checkout-2", ls.Critical, 2, 0)
	t.arrive(6, "checkout-3", ls.Critical, 2, 0)
	t.release(20, "checkout-1")
	t.arrive(21, "checkout-4", ls.Critical, 2, 30)
	t.release(600, "browse-1")

	lifoCfg := ls.Config{Workers: 1, MaxQueue: 10, AdaptiveLIFO: true, Interval: 100 * time.Millisecond}
	l := &tracer{core: ls.MustCore(lifoCfg), reqs: map[string]*ls.Request{}}
	l.arrive(0, "a", ls.Normal, 1, 0)
	l.arrive(10, "b", ls.Normal, 1, 0)
	l.arrive(20, "c", ls.Normal, 1, 0)
	l.arrive(30, "d", ls.Normal, 1, 0)
	l.release(50, "a")
	l.arrive(60, "e", ls.Normal, 1, 0)
	l.release(150, "b")
	l.release(170, "e")

	return map[string]any{
		"priority_config": fmt.Sprintf("2 workers, queue 3 (capacity 5), class limits critical 100%% / normal 90%% / background 60%% / retry 50%%, "+
			"deadlines with cost unit 10 ms, CoDel target %v interval %v", ls.PresetTarget, ls.PresetInterval),
		"priority_steps": t.steps,
		"lifo_config":    "1 worker, queue 10, adaptive LIFO with a 100 ms interval, no queue timeouts",
		"lifo_steps":     l.steps,
	}
}

// ---------------------------------------------------------------------------
// 3. Client-side adaptive throttling and the retry budget.

// ThrottleSecond is one second of the throttle trace.
type ThrottleSecond struct {
	T             int     `json:"t"`
	Phase         string  `json:"phase"`
	Wanted        int     `json:"wanted"`
	Sent          int     `json:"sent"`
	Accepted      int     `json:"accepted"`
	RejectedLocal int     `json:"rejected_locally"`
	RequestsWin   float64 `json:"requests_in_window"`
	AcceptsWin    float64 `json:"accepts_in_window"`
	ProbabilityPc float64 `json:"reject_probability_pct"`
}

// ClientThrottling drives a Throttle (K = 2, 10 s window) with 100
// requests a second: the backend accepts everything for 5 s, then only 20
// a second for 15 s (it is overloaded and sheds the rest), then everything
// again.
func ClientThrottling() map[string]any {
	clock := ls.NewManualClock(ls.Epoch)
	th := ls.NewThrottle(2, 10*time.Second, 10, clock, 42)
	var rows []ThrottleSecond
	for sec := 0; sec < 35; sec++ {
		phase, capacity := "healthy", 1000
		if sec >= 5 && sec < 20 {
			phase, capacity = "overloaded (accepts 20/s)", 20
		}
		row := ThrottleSecond{T: sec, Phase: phase}
		for i := 0; i < 100; i++ {
			clock.Set(ls.Epoch.Add(time.Duration(sec)*time.Second + time.Duration(i)*10*time.Millisecond))
			row.Wanted++
			if !th.Allow() {
				row.RejectedLocal++
				continue
			}
			row.Sent++
			accepted := row.Accepted < capacity
			th.Done(accepted)
			if accepted {
				row.Accepted++
			}
		}
		req, acc, _ := th.Totals()
		row.RequestsWin, row.AcceptsWin = req, acc
		row.ProbabilityPc = math.Round(th.Probability()*1000) / 10
		rows = append(rows, row)
	}
	// Steady state: a client that wants W req/s from a backend that can
	// accept C req/s ends with p = max(0, 1 - K x C / W) and sends
	// min(W, K x C): K times what the backend can take, never more.
	var formula []map[string]float64
	for _, ratio := range []float64{1, 1.5, 2, 4, 10, 100} {
		p := math.Max(0, 1-2/ratio)
		formula = append(formula, map[string]float64{"demand_over_capacity": ratio,
			"reject_probability_pct": math.Round(p*1000) / 10, "sent_over_capacity": math.Round(100*ratio*(1-p)) / 100})
	}

	// Retry budget: 100 first attempts that all fail.
	b := ls.NewRetryBudget(0.1, 10)
	granted := 0
	for i := 0; i < 100; i++ {
		b.OnFirstAttempt()
		for r := 0; r < 2; r++ {
			if b.TryRetry() {
				granted++
			}
		}
	}
	tokens, _, denied := b.Stats()
	return map[string]any{
		"throttle":     "K = 2, window 10 s in 10 buckets; the client wants to send 100 requests a second",
		"seconds":      rows,
		"steady_state": formula,
		"retry_budget": map[string]any{"ratio": 0.1, "max_tokens": 10, "first_attempts": 100, "retries_wanted": 200,
			"retries_granted": granted, "retries_denied": denied, "tokens_left": math.Round(tokens*100) / 100},
	}
}

// ---------------------------------------------------------------------------
// 4. Tenants and cost.

// TenantAndCost runs the fairness and cost-aware simulations.
func TenantAndCost() map[string]any {
	return map[string]any{
		"tenants": map[string]any{"workload": "2,000 req/s on one node (2x); tenant big sends 75%, three small tenants 8.3% each; queue 64; fair share with TenantBurst 1.0",
			"results": sim.RunAll(sim.TenantComparison())},
		"cost": map[string]any{"workload": "2,000 req/s on one node (2x); search is 10% of requests but 6 of every 16 units of work; queue 64; " +
			"requests with cost >= 5 refused once 25% of capacity is held",
			"results": sim.RunAll(sim.CostComparison())},
	}
}

// ---------------------------------------------------------------------------
// 5. Health, readiness and the load balancer.

// HealthVsReadiness runs the fleet simulations.
func HealthVsReadiness() map[string]any {
	return map[string]any{
		"workload": "3 nodes behind a balancer, 2,000 req/s; A and B have 16 workers (1,000 req/s each), C has 8 (500 req/s); " +
			"probes every second; not ready when 5% of the last second's requests were shed; a liveness failure restarts the node for 15 s",
		"results": sim.RunAll(sim.FleetComparison()),
	}
}

// ---------------------------------------------------------------------------
// 6. Shed only before side effects.

// CheckoutStep is one request of the side-effect scenario.
type CheckoutStep struct {
	Request  string `json:"request"`
	Status   int    `json:"status"`
	Reason   string `json:"reason,omitempty"`
	Replayed bool   `json:"replayed,omitempty"`
	Reserved int    `json:"reserved_units_after"`
	Ordered  int    `json:"ordered_units_after"`
}

// ShedBeforeSideEffects runs one checkout against a slow store (each half
// of the work takes twice its estimate), with a 25 ms deadline, then the
// client's retry with the same Idempotency-Key, once with the bug (a
// deadline check between the two writes) and once with the fix.
func ShedBeforeSideEffects() map[string]any {
	out := map[string]any{"setup": "checkout cost 2 x 10 ms (estimated 20 ms), each half really takes 2x its estimate; " +
		"deadline 25 ms; then a retry with the same Idempotency-Key and a fresh 1 s deadline"}
	for _, bug := range []bool{true, false} {
		clock := ls.NewManualClock(ls.Epoch)
		svc, err := ls.NewService(ls.ServiceConfig{
			Shed:                 ls.MustPreset(ls.StrategyPriority, 4, 10*time.Millisecond),
			Clock:                clock,
			Work:                 func(_ context.Context, d time.Duration) { clock.Advance(2 * d) },
			Stock:                map[string]int{"sku-1": 10},
			BugShedBetweenWrites: bug,
		})
		if err != nil {
			panic(err)
		}
		h := svc.Handler()
		var steps []CheckoutStep
		for i, deadline := range []int{25, 1000} {
			req := httptest.NewRequest(http.MethodPost, "/checkout", bytes.NewBufferString(`{"item":"sku-1","qty":1}`))
			req.Header.Set(ls.HeaderIdemKey, "order-key-1")
			req.Header.Set(ls.HeaderDeadline, strconv.Itoa(deadline))
			req.Header.Set(ls.HeaderAttempt, strconv.Itoa(i+1))
			rec := httptest.NewRecorder()
			h.ServeHTTP(rec, req)
			reserved, ordered, _ := svc.Store().Totals()
			name := "first attempt, deadline 25 ms"
			if i == 1 {
				name = "retry, same key, deadline 1 s"
			}
			steps = append(steps, CheckoutStep{Request: name, Status: rec.Code, Reason: reasonOf(rec),
				Replayed: bytes.Contains(rec.Body.Bytes(), []byte(`"replayed":true`)), Reserved: reserved, Ordered: ordered})
		}
		reserved, ordered, orders := svc.Store().Totals()
		key := "fixed"
		if bug {
			key = "bug"
		}
		out[key] = map[string]any{"steps": steps, "reserved_units": reserved, "ordered_units": ordered, "orders": orders,
			"leaked_units": reserved - ordered, "partial_writes": svc.Metrics().Partial.Total(),
			"elapsed_virtual_ms": msOf(clock.Now().Sub(ls.Epoch))}
	}
	return out
}

func reasonOf(rec *httptest.ResponseRecorder) string {
	if r := rec.Header().Get(ls.HeaderShedReason); r != "" {
		return r
	}
	if rec.Code == http.StatusServiceUnavailable {
		return "deadline (after the first write)"
	}
	return ""
}
