// Package scenarios holds the deterministic scripts behind the worked
// examples and the regression golden files. cmd/golden writes their output
// to tests/regression/golden, cmd/demo prints it, and the regression tests
// run them again and compare, so the three can never drift apart.
//
// Every scenario runs the real code of the lesson on a ManualClock.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"context"
	"errors"
	"fmt"
	"math"
	"strings"
	"time"

	cb "tutorials/system-design/patterns/circuit-breaker"
	"tutorials/system-design/patterns/circuit-breaker/internal/sim"
)

// Golden maps a golden-file name (without .json) to the value stored in it.
type Golden map[string]any

// Examples are the worked examples, in README order.
var Examples = []string{"state_machine", "sliding_windows", "per_endpoint_vs_per_host", "fallbacks", "shared_vs_local", "outlier_ejection"}

// All runs every scenario, the simulations included.
func All() Golden {
	g := Golden{
		"state_machine":            StateMachine(),
		"sliding_windows":          SlidingWindows(),
		"per_endpoint_vs_per_host": PerEndpointVsPerHost(),
		"fallbacks":                Fallbacks(),
		"shared_vs_local":          SharedVsLocal(),
		"outlier_ejection":         OutlierEjection(),
	}
	for k, v := range Simulations() {
		g[k] = v
	}
	return g
}

// Simulations runs the three load-test simulations.
func Simulations() Golden {
	var open []sim.Result
	for _, c := range sim.OpenDurationComparison() {
		open = append(open, sim.RunAveraged(c, sim.OpenDurationSeeds))
	}
	return Golden{
		"load_test_simulation":     map[string]any{"workload": sim.Workload(), "results": sim.RunAll(sim.BreakerComparison())},
		"retry_simulation":         map[string]any{"workload": "same as load_test_simulation, 10 client instances, count windows", "results": sim.RunAll(sim.RetryComparison())},
		"open_duration_simulation": map[string]any{"workload": "10 instances, 1,000 req/s, 10 s healthy, 90 s failing fast, 40 s healthy; averaged over 8 seeds", "results": open},
	}
}

var errBoom = errors.New("dependency failed")

func secs(d time.Duration) float64 { return math.Round(d.Seconds()*1000) / 1000 }

// ---------------------------------------------------------------------------
// 1. The state machine, step by step.

// Step is one line of the state-machine trace.
type Step struct {
	AtS          float64 `json:"at_s"`
	Action       string  `json:"action"`
	Result       string  `json:"result"`
	State        string  `json:"state"`
	RetryAfterMs int64   `json:"retry_after_ms,omitempty"`
}

// Transition is one state change.
type Transition struct {
	AtS       float64 `json:"at_s"`
	From      string  `json:"from"`
	To        string  `json:"to"`
	Reason    string  `json:"reason"`
	OpenForMs int64   `json:"open_for_ms,omitempty"`
}

// StateMachine drives a small count breaker (last 10 calls, at least 5,
// open at 50%, 2 probes, open 1 s doubling to 8 s) through every transition.
func StateMachine() map[string]any {
	clock := cb.NewManualClock(cb.Epoch)
	var transitions []Transition
	cfg := cb.DefaultConfig("demo")
	cfg.WindowSize, cfg.MinimumCalls, cfg.HalfOpenProbes = 10, 5, 2
	cfg.OpenDuration, cfg.MaxOpenDuration = time.Second, 8*time.Second
	cfg.Clock = clock
	cfg.OnEvent = func(e cb.Event) {
		if e.Kind == cb.EventTransition {
			transitions = append(transitions, Transition{AtS: secs(e.At.Sub(cb.Epoch)), From: e.From.String(), To: e.To.String(),
				Reason: e.Reason, OpenForMs: e.OpenFor.Milliseconds()})
		}
	}
	b := cb.MustNew(cfg)
	var steps []Step
	call := func(label string, fail bool) *cb.Permit {
		p, err := b.Acquire()
		st := Step{AtS: secs(clock.Now().Sub(cb.Epoch)), Action: label}
		if err != nil {
			var rej *cb.RejectedError
			errors.As(err, &rej)
			st.Result = "rejected"
			st.RetryAfterMs = rej.RetryAfter.Milliseconds()
			st.State = b.State().String()
			steps = append(steps, st)
			return nil
		}
		if fail {
			p.Record(errBoom, 20*time.Millisecond)
			st.Result = "failed"
		} else {
			p.Record(nil, 20*time.Millisecond)
			st.Result = "ok"
		}
		if p.Probe() {
			st.Result += " (probe)"
		}
		st.State = b.State().String()
		steps = append(steps, st)
		return p
	}
	for i := 0; i < 3; i++ {
		call("call", false)
	}
	// A slow call starts while closed; its answer comes back much later.
	late, _ := b.Acquire()
	for i := 0; i < 3; i++ {
		clock.Advance(10 * time.Millisecond)
		call("call", true)
	}
	clock.Advance(480 * time.Millisecond)
	call("call while open", false)
	clock.Advance(520 * time.Millisecond) // 1 s after opening
	p1, _ := b.Acquire()
	steps = append(steps, Step{AtS: secs(clock.Now().Sub(cb.Epoch)), Action: "probe 1 starts", Result: "permitted", State: b.State().String()})
	call("probe 2", false)
	call("third call while half-open", false)
	late.Record(nil, 1100*time.Millisecond)
	steps = append(steps, Step{AtS: secs(clock.Now().Sub(cb.Epoch)), Action: "answer of the slow call started while closed",
		Result: "ignored (late)", State: b.State().String()})
	p1.Record(errBoom, 20*time.Millisecond)
	steps = append(steps, Step{AtS: secs(clock.Now().Sub(cb.Epoch)), Action: "probe 1 answers", Result: "failed", State: b.State().String()})
	clock.Advance(2 * time.Second)
	call("probe", false)
	call("probe", false)
	for i := 0; i < 5; i++ {
		clock.Advance(100 * time.Millisecond)
		call("call", true)
	}
	snap := b.Snapshot()
	return map[string]any{
		"config":      "last 10 calls, at least 5 calls, open at 50% failures, 2 probes, open 1 s doubling up to 8 s",
		"steps":       steps,
		"transitions": transitions,
		"counters":    snap.Counters,
	}
}

// ---------------------------------------------------------------------------
// 2. Count window versus time window.

// WindowRow is the failure rate each window reports at one moment.
type WindowRow struct {
	AtS          float64 `json:"at_s"`
	CountCalls   int     `json:"count_window_calls"`
	CountFailPct float64 `json:"count_window_failure_pct"`
	TimeCalls    int     `json:"time_window_calls"`
	TimeFailPct  float64 `json:"time_window_failure_pct"`
}

// SlidingWindows feeds the same traffic to a count window (last 20 calls)
// and a time window (10 buckets of 1 s): at low traffic the count window
// remembers an old burst of failures for a long time; at high traffic the
// time window takes seconds to notice a total outage.
func SlidingWindows() map[string]any {
	// Low traffic: 10 failures in the first second, then one success every 2 s.
	cw, tw := cb.NewCountWindow(20), cb.NewTimeWindow(10, time.Second)
	var low []WindowRow
	t0 := cb.Epoch
	for i := 0; i < 10; i++ {
		at := t0.Add(time.Duration(i) * 100 * time.Millisecond)
		cw.Record(at, true, false)
		tw.Record(at, true, false)
	}
	next := 2 * time.Second
	for _, probe := range []time.Duration{time.Second, 5 * time.Second, 10 * time.Second, 15 * time.Second, 30 * time.Second, 60 * time.Second} {
		for ; next <= probe; next += 2 * time.Second {
			cw.Record(t0.Add(next), false, false)
			tw.Record(t0.Add(next), false, false)
		}
		at := t0.Add(probe)
		cs, ts := cw.Stats(at), tw.Stats(at)
		low = append(low, WindowRow{AtS: probe.Seconds(), CountCalls: cs.Calls, CountFailPct: round2(cs.FailureRate()),
			TimeCalls: ts.Calls, TimeFailPct: round2(ts.FailureRate())})
	}
	// High traffic: 1,000 calls/s, healthy for 10 s, then every call fails.
	// When does each breaker open?
	openAt := func(cfg cb.Config) float64 {
		clock := cb.NewManualClock(t0)
		cfg.Clock = clock
		cfg.SlowCallRateThreshold = 0
		b := cb.MustNew(cfg)
		for i := 0; i < 30000; i++ {
			clock.Set(t0.Add(time.Duration(i) * time.Millisecond))
			p, err := b.Acquire()
			if err != nil {
				return secs(clock.Now().Sub(t0) - 10*time.Second)
			}
			if i >= 10000 {
				p.Record(errBoom, time.Millisecond)
			} else {
				p.Record(nil, time.Millisecond)
			}
		}
		return -1
	}
	return map[string]any{
		"low_traffic": map[string]any{
			"traffic": "10 failures in the first second, then 1 success every 2 s",
			"rows":    low,
		},
		"high_traffic": map[string]any{
			"traffic":                            "1,000 calls/s, healthy for 10 s, then 100% failures; threshold 50%",
			"count_window_last_50_opens_after_s": openAt(cb.DefaultConfig("count")),
			"time_window_10s_opens_after_s":      openAt(cb.DefaultTimeConfig("time")),
		},
	}
}

func round2(v float64) float64 { return math.Round(v*100) / 100 }

// ---------------------------------------------------------------------------
// 3. Per-endpoint versus per-host breakers, hot and cold endpoints.

// PerEndpointVsPerHost: host inventory serves /search (now failing) and
// /profile (healthy), 200 calls each, interleaved, at 100 calls/s.
func PerEndpointVsPerHost() map[string]any {
	run := func(scope cb.Scope) map[string]any {
		clock := cb.NewManualClock(cb.Epoch)
		base := cb.DefaultConfig("")
		base.Clock = clock
		g := cb.NewGroup(base, 100, 1)
		stats := map[string]map[string]int{"/search": {}, "/profile": {}}
		for i := 0; i < 400; i++ {
			clock.Advance(10 * time.Millisecond)
			route := "/search"
			if i%2 == 1 {
				route = "/profile"
			}
			b := g.Get(scope.Key("inventory", "GET", route))
			p, err := b.Acquire()
			switch {
			case err != nil:
				stats[route]["rejected"]++
			case route == "/search":
				p.Record(errBoom, 5*time.Millisecond)
				stats[route]["failed"]++
			default:
				p.Record(nil, 5*time.Millisecond)
				stats[route]["ok"]++
			}
		}
		return map[string]any{"breakers": g.Keys(), "calls": stats}
	}
	// Skew: /hot gets 95% of the traffic, /cold 5%; both start failing at
	// once. Count windows need MinimumCalls calls before they can open.
	clock := cb.NewManualClock(cb.Epoch)
	base := cb.DefaultConfig("")
	base.Clock = clock
	g := cb.NewGroup(base, 100, 1)
	firstRejected := map[string]float64{} // the call after the one that opened the breaker
	failedBeforeOpen := map[string]int{}
	for i := 0; i < 2000; i++ {
		clock.Advance(10 * time.Millisecond) // 100 calls/s in total
		route := "/hot"
		if i%20 == 19 {
			route = "/cold"
		}
		b := g.Get(cb.PerEndpoint.Key("inventory", "GET", route))
		p, err := b.Acquire()
		if err != nil {
			if _, ok := firstRejected[route]; !ok {
				firstRejected[route] = secs(clock.Now().Sub(cb.Epoch))
			}
			continue
		}
		if _, ok := firstRejected[route]; !ok {
			failedBeforeOpen[route]++
		}
		p.Record(errBoom, 5*time.Millisecond)
	}
	// Route templates keep the number of breakers bounded.
	raw, templated := map[string]bool{}, map[string]bool{}
	for i := 0; i < 1000; i++ {
		path := fmt.Sprintf("/users/%d/orders", i)
		raw[cb.PerEndpoint.Key("orders", "GET", path)] = true
		templated[cb.PerEndpoint.Key("orders", "GET", cb.RouteTemplate(path))] = true
	}
	return map[string]any{
		"isolation": map[string]any{
			"traffic":      "/search fails every call, /profile is healthy; 200 calls each, interleaved, 100 calls/s",
			"per_host":     run(cb.PerHost),
			"per_endpoint": run(cb.PerEndpoint),
		},
		"skew": map[string]any{
			"traffic":                  "both endpoints fail; /hot gets 95 of every 100 calls, /cold 5",
			"first_rejection_at_s":     firstRejected,
			"failed_calls_before_open": failedBeforeOpen,
		},
		"route_templates": map[string]any{
			"paths":                      "1,000 paths /users/<id>/orders",
			"breakers_keyed_by_raw_path": len(raw),
			"breakers_keyed_by_route":    len(templated),
			"route":                      cb.RouteTemplate("/users/42/orders"),
		},
	}
}

// ---------------------------------------------------------------------------
// 4. Fallbacks and the stale read they allow.

// FallbackRow is one answer.
type FallbackRow struct {
	AtS    float64 `json:"at_s"`
	Route  string  `json:"route"`
	Source string  `json:"source"`
	Value  string  `json:"value"`
	AgeS   float64 `json:"age_s,omitempty"`
	Note   string  `json:"note,omitempty"`
}

// Fallbacks: a price is cached at t=0; the dependency goes down at t=5 and
// the price changes at t=10 while it is down; reads during the outage get
// the cached (stale) price until it is older than 60 s. Stock has a default,
// recommendations a degraded answer, and a 404 is never replaced.
func Fallbacks() map[string]any {
	clock := cb.NewManualClock(cb.Epoch)
	truth := map[string]int{"sku-1": 1999}
	down := false
	price := &cb.Fallback[int]{Cache: cb.NewStaleCache[int](60*time.Second, 0, clock)}
	stock := &cb.Fallback[string]{Default: func(string) string { return "unknown (confirmed at checkout)" }}
	recs := &cb.Fallback[string]{Degraded: func(string) (string, bool) { return "popular: sku-1, sku-2, sku-3", true }}
	var rows []FallbackRow
	at := func() float64 { return secs(clock.Now().Sub(cb.Epoch)) }
	getPrice := func(sku, note string) {
		a, err := price.Get(context.Background(), sku, func(context.Context) (int, error) {
			if strings.HasPrefix(sku, "missing") {
				return 0, cb.NotAFailure(errors.New("404 not found"))
			}
			if down {
				return 0, &cb.RejectedError{Breaker: "pricing", State: cb.Open, RetryAfter: time.Second}
			}
			return truth[sku], nil
		})
		v := fmt.Sprintf("%d", a.Value)
		switch {
		case cb.IsRejected(err):
			v = "error: breaker open, 503 to the caller"
		case err != nil:
			v = "error: " + err.Error()
		}
		rows = append(rows, FallbackRow{AtS: at(), Route: "price " + sku, Source: string(a.Source), Value: v, AgeS: secs(a.Age), Note: note})
	}
	getPrice("sku-1", "dependency healthy, value cached")
	clock.Set(cb.Epoch.Add(5 * time.Second))
	down = true
	getPrice("sku-1", "breaker open, cached value is still true")
	clock.Set(cb.Epoch.Add(10 * time.Second))
	truth["sku-1"] = 2499
	getPrice("sku-1", "price changed to 2499 at the dependency: stale read")
	getPrice("sku-2", "never cached and no safe default: the caller gets an error")
	clock.Set(cb.Epoch.Add(61 * time.Second))
	getPrice("sku-1", "cached value older than 60 s: refused")
	down = false
	getPrice("missing-9", "404 is not a failure and is never replaced by a fallback")
	getPrice("sku-1", "dependency back: fresh value replaces the cache")
	down = true
	s, _ := stock.Get(context.Background(), "sku-1", func(context.Context) (string, error) { return "", errBoom })
	rows = append(rows, FallbackRow{AtS: at(), Route: "stock sku-1", Source: string(s.Source), Value: s.Value, Note: "a fixed safe answer"})
	r, _ := recs.Get(context.Background(), "alice", func(context.Context) (string, error) { return "", errBoom })
	rows = append(rows, FallbackRow{AtS: at(), Route: "recommendations alice", Source: string(r.Source), Value: r.Value, Note: "worse, but useful"})
	return map[string]any{"max_stale_s": 60, "rows": rows}
}

// ---------------------------------------------------------------------------
// 5. One breaker per client instance versus one shared breaker.

// FleetOutcome counts what callers saw.
type FleetOutcome struct {
	Failed             int `json:"failed"`
	Rejected           int `json:"rejected"`
	RejectedButHealthy int `json:"rejected_but_path_was_healthy"`
	Ok                 int `json:"ok"`
}

// SharedVsLocal: 10 client instances, 100 calls each, interleaved. In
// "one_bad_path" only instance 3's calls fail (its zone lost its route to
// the dependency); in "dependency_down" every call fails.
func SharedVsLocal() map[string]any {
	run := func(shared bool, threshold float64, failing func(inst int) bool) FleetOutcome {
		clock := cb.NewManualClock(cb.Epoch)
		cfg := cb.DefaultConfig("")
		cfg.Clock = clock
		cfg.FailureRateThreshold = threshold
		cfg.OpenDuration, cfg.MaxOpenDuration = 30*time.Second, 30*time.Second
		breakers := make([]*cb.Breaker, 10)
		one := cb.MustNew(cfg)
		for i := range breakers {
			if shared {
				breakers[i] = one
			} else {
				breakers[i] = cb.MustNew(cfg)
			}
		}
		var out FleetOutcome
		for round := 0; round < 100; round++ {
			for inst := 0; inst < 10; inst++ {
				clock.Advance(time.Millisecond)
				p, err := breakers[inst].Acquire()
				switch {
				case err != nil:
					out.Rejected++
					if !failing(inst) {
						out.RejectedButHealthy++
					}
				case failing(inst):
					p.Record(errBoom, 5*time.Millisecond)
					out.Failed++
				default:
					p.Record(nil, 5*time.Millisecond)
					out.Ok++
				}
			}
		}
		return out
	}
	onlyThree := func(i int) bool { return i == 3 }
	all := func(int) bool { return true }
	return map[string]any{
		"traffic": "10 client instances x 100 calls, interleaved; breaker: last 50 calls, at least 20, open at 50%",
		"one_bad_path": map[string]any{
			"local_breakers":              run(false, 50, onlyThree),
			"shared_breaker":              run(true, 50, onlyThree),
			"shared_breaker_threshold_10": run(true, 10, onlyThree),
		},
		"dependency_down": map[string]any{
			"local_breakers": run(false, 50, all),
			"shared_breaker": run(true, 50, all),
		},
	}
}

// ---------------------------------------------------------------------------
// 6. Outlier ejection at the load balancer versus a client breaker.

// OutlierEjection: 5 upstream hosts behind one name, host-3 fails every
// request, 1,000 requests at 100/s round robin.
func OutlierEjection() map[string]any {
	hosts := []string{"host-1", "host-2", "host-3", "host-4", "host-5"}
	bad := func(h string) bool { return h == "host-3" }
	clientBreaker := func(threshold float64) FleetOutcome {
		clock := cb.NewManualClock(cb.Epoch)
		cfg := cb.DefaultConfig("catalog")
		cfg.Clock = clock
		cfg.FailureRateThreshold = threshold
		b := cb.MustNew(cfg)
		var out FleetOutcome
		for i := 0; i < 1000; i++ {
			clock.Advance(10 * time.Millisecond)
			h := hosts[i%len(hosts)]
			p, err := b.Acquire()
			switch {
			case err != nil:
				out.Rejected++
				if !bad(h) {
					out.RejectedButHealthy++
				}
			case bad(h):
				p.Record(errBoom, 5*time.Millisecond)
				out.Failed++
			default:
				p.Record(nil, 5*time.Millisecond)
				out.Ok++
			}
		}
		return out
	}
	clock := cb.NewManualClock(cb.Epoch)
	ej := cb.NewOutlierEjector(cb.DefaultOutlierConfig(), clock, hosts...)
	var lbOut FleetOutcome
	var ejectedAt []float64
	for i := 0; i < 1000; i++ {
		clock.Advance(10 * time.Millisecond)
		h := ej.Pick()
		if bad(h) {
			lbOut.Failed++
			if ej.Record(h, false) {
				ejectedAt = append(ejectedAt, secs(clock.Now().Sub(cb.Epoch)))
			}
		} else {
			lbOut.Ok++
			ej.Record(h, true)
		}
	}
	return map[string]any{
		"traffic":                        "5 hosts, host-3 fails every request, 1,000 requests at 100/s, round robin",
		"client_breaker_threshold_50":    clientBreaker(50),
		"client_breaker_threshold_20":    clientBreaker(20),
		"load_balancer_outlier_ejection": lbOut,
		"ejected_at_s":                   ejectedAt,
		"ejection_rule":                  "5 failures in a row, 30 s x times ejected, at most 50% of hosts",
	}
}
