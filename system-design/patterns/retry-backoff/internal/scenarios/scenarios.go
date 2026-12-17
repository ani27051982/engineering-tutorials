// Package scenarios holds the deterministic scripts behind the worked
// examples and the regression golden files. The generator (cmd/golden)
// writes their output to tests/regression/golden, the regression tests run
// them again and compare, the demo prints them and the diagram module draws
// them. Keeping the scripts in one place means none of these can drift.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"context"
	"fmt"
	"math"
	"net"
	"net/http"
	"os"
	"syscall"
	"time"

	retry "tutorials/system-design/patterns/retry-backoff"
	"tutorials/system-design/patterns/retry-backoff/internal/sim"
)

// Golden maps a golden-file name (without .json) to the value stored in it.
type Golden map[string]any

// All runs every scenario.
func All() Golden {
	return Golden{
		"backoff_policies":     BackoffPolicies(),
		"retryable_errors":     RetryableErrors(),
		"retry_amplification":  RetryAmplification(),
		"thundering_herd":      ThunderingHerd(),
		"hedged_requests":      HedgedRequests(),
		"load_test_simulation": LoadTestSimulation(),
		"partitioned_budgets":  PartitionedBudgets(),
		"consistency":          Consistency(),
	}
}

var epoch = time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)

func msf(d time.Duration) float64 { return math.Round(float64(d.Microseconds())/10) / 100 }
func r2(v float64) float64        { return math.Round(v*100) / 100 }

// ---------------------------------------------------------------------------
// 1. Backoff policies
// ---------------------------------------------------------------------------

// PolicyRow is one policy's delays.
type PolicyRow struct {
	Name         string    `json:"name"`
	DelaysMs     []float64 `json:"delays_ms"`        // before retries 1..8, one seeded run
	TotalWaitMs  float64   `json:"total_wait_ms"`    // sum of the above
	MeanRetry5Ms float64   `json:"mean_retry5_ms"`   // mean delay before retry 5 over 10,000 draws
	MinRetry5Ms  float64   `json:"min_retry5_ms"`    // smallest of those draws
	MaxRetry5Ms  float64   `json:"max_retry5_ms"`    // largest of those draws
	SpreadRetry5 float64   `json:"spread_retry5_ms"` // standard deviation: how far apart two clients end up
}

// DeadlineStep is one attempt of the deadline example.
type DeadlineStep struct {
	Attempt   int     `json:"attempt"`
	StartMs   float64 `json:"start_ms"`
	TimeoutMs float64 `json:"timeout_ms"`
	EndMs     float64 `json:"end_ms"`
	Then      string  `json:"then"`
}

// BackoffPolicies lists the delays of every policy (base 100 ms, cap 2 s)
// and walks one request through a deadline with per-try timeouts.
func BackoffPolicies() map[string]any {
	base, cap := 100*time.Millisecond, 2*time.Second
	policies := []retry.Backoff{
		retry.Fixed{D: base},
		retry.Exponential{Base: base},
		retry.Capped{Base: base, Cap: cap},
		retry.FullJitter{Base: base, Cap: cap},
		retry.EqualJitter{Base: base, Cap: cap},
		retry.DecorrelatedJitter{Base: base, Cap: cap},
	}
	var rows []PolicyRow
	for _, b := range policies {
		rng := retry.NewRand(42)
		row := PolicyRow{Name: b.Name()}
		prev := time.Duration(0)
		total := time.Duration(0)
		for n := 1; n <= 8; n++ {
			d := b.Delay(n, prev, rng)
			row.DelaysMs = append(row.DelaysMs, msf(d))
			total += d
			prev = d
		}
		row.TotalWaitMs = msf(total)
		// Retry 5 over many clients. Decorrelated jitter depends on the
		// previous delay, so each client walks its own chain of 5.
		rng = retry.NewRand(7)
		var sum, sq float64
		lo, hi := math.Inf(1), math.Inf(-1)
		const draws = 10000
		for i := 0; i < draws; i++ {
			prev := time.Duration(0)
			var d time.Duration
			for n := 1; n <= 5; n++ {
				d = b.Delay(n, prev, rng)
				prev = d
			}
			v := float64(d) / float64(time.Millisecond)
			sum, sq = sum+v, sq+v*v
			lo, hi = math.Min(lo, v), math.Max(hi, v)
		}
		mean := sum / draws
		row.MeanRetry5Ms, row.MinRetry5Ms, row.MaxRetry5Ms = r2(mean), r2(lo), r2(hi)
		row.SpreadRetry5 = r2(math.Sqrt(math.Max(0, sq/draws-mean*mean)))
		rows = append(rows, row)
	}
	return map[string]any{
		"base_ms":  100,
		"cap_ms":   2000,
		"policies": rows,
		"deadline": deadlineExample(),
	}
}

// deadlineExample: a server that never answers, a 1 s deadline, 300 ms per
// try, capped backoff from 100 ms. Each attempt ends at its timeout; the
// last one gets only what is left of the deadline, and the client stops
// instead of starting an attempt it cannot finish.
func deadlineExample() map[string]any {
	p := &retry.Policy{MaxAttempts: 5, Backoff: retry.Capped{Base: 100 * time.Millisecond, Cap: time.Second},
		PerTryTimeout: 300 * time.Millisecond}
	deadline := epoch.Add(time.Second)
	now := epoch
	prev := time.Duration(0)
	var steps []DeadlineStep
	for attempt := 1; ; attempt++ {
		t := p.TryTimeout(now, deadline)
		end := now.Add(t)
		step := DeadlineStep{Attempt: attempt, StartMs: msf(now.Sub(epoch)), TimeoutMs: msf(t), EndMs: msf(end.Sub(epoch))}
		v := retry.Classify(true, retry.Attempt{Err: retry.ErrPerTryTimeout}, end)
		d := p.Next(attempt, v, prev, end, deadline)
		if !d.Retry {
			step.Then = "stop: " + d.Reason
			steps = append(steps, step)
			break
		}
		step.Then = fmt.Sprintf("retry after %.0f ms", msf(d.Delay))
		steps = append(steps, step)
		now, prev = end.Add(d.Delay), d.Delay
	}
	return map[string]any{
		"deadline_ms": 1000, "per_try_timeout_ms": 300, "max_attempts": 5,
		"steps": steps,
		"note":  "without a per-try timeout the first attempt would wait the whole second and there would be no retry at all",
	}
}

// ---------------------------------------------------------------------------
// 2. Which errors are retryable
// ---------------------------------------------------------------------------

// ErrorRow is one case of the classification table.
type ErrorRow struct {
	Case        string  `json:"case"`
	Method      string  `json:"method"`
	Key         bool    `json:"idempotency_key"`
	Verdict     string  `json:"verdict"`
	Retry       bool    `json:"retry"`
	RetryAfterS float64 `json:"retry_after_s"`
	Decision    string  `json:"decision"` // what the policy does after the first attempt
	DelayMs     float64 `json:"delay_ms"`
}

// RetryableErrors classifies typical failures and shows what a policy
// (3 attempts, 100 ms fixed backoff, Retry-After honoured up to 30 s) does.
func RetryableErrors() []ErrorRow {
	now := epoch
	reset := &net.OpError{Op: "read", Net: "tcp", Err: os.NewSyscallError("read", syscall.ECONNRESET)}
	refused := &net.OpError{Op: "dial", Net: "tcp", Err: os.NewSyscallError("connect", syscall.ECONNREFUSED)}
	hdr := func(kv ...string) http.Header {
		h := http.Header{}
		for i := 0; i+1 < len(kv); i += 2 {
			h.Set(kv[i], kv[i+1])
		}
		return h
	}
	cases := []struct {
		name, method string
		key          bool
		a            retry.Attempt
	}{
		{"503 Service Unavailable", "GET", false, retry.Attempt{Status: 503}},
		{"503 with Retry-After: 2", "GET", false, retry.Attempt{Status: 503, Header: hdr("Retry-After", "2")}},
		{"503 on a POST", "POST", false, retry.Attempt{Status: 503}},
		{"503 on a POST with Idempotency-Key", "POST", true, retry.Attempt{Status: 503}},
		{"502 Bad Gateway on a PUT", "PUT", false, retry.Attempt{Status: 502}},
		{"504 Gateway Timeout", "GET", false, retry.Attempt{Status: 504}},
		{"429 with Retry-After: 1 on a POST", "POST", false, retry.Attempt{Status: 429, Header: hdr("Retry-After", "1")}},
		{"429 with Retry-After as a date 120 s ahead", "GET", false, retry.Attempt{Status: 429, Header: hdr("Retry-After", now.Add(120*time.Second).Format(http.TimeFormat))}},
		{"503 with X-Retry-Pushback-Ms: -1", "GET", false, retry.Attempt{Status: 503, Header: hdr(retry.PushbackHeader, "-1")}},
		{"500 Internal Server Error", "GET", false, retry.Attempt{Status: 500}},
		{"400 Bad Request", "GET", false, retry.Attempt{Status: 400}},
		{"404 Not Found", "GET", false, retry.Attempt{Status: 404}},
		{"connection reset", "GET", false, retry.Attempt{Err: reset}},
		{"connection reset on a POST", "POST", false, retry.Attempt{Err: reset}},
		{"connection refused on a POST", "POST", false, retry.Attempt{Err: refused}},
		{"per-try timeout", "GET", false, retry.Attempt{Err: retry.ErrPerTryTimeout}},
		{"caller cancelled", "GET", false, retry.Attempt{Err: context.Canceled}},
	}
	var rows []ErrorRow
	for _, c := range cases {
		key := ""
		if c.key {
			key = "order-42"
		}
		v := retry.Classify(retry.Idempotent(c.method, key), c.a, now)
		p := &retry.Policy{MaxAttempts: 3, Backoff: retry.Fixed{D: 100 * time.Millisecond}}
		d := p.Next(1, v, 0, now, time.Time{})
		row := ErrorRow{Case: c.name, Method: c.method, Key: c.key, Verdict: v.Reason, Retry: v.Retry,
			RetryAfterS: v.RetryAfter.Seconds(), Decision: "stop: " + d.Reason}
		if d.Retry {
			row.Decision, row.DelayMs = "retry", msf(d.Delay)
		}
		rows = append(rows, row)
	}
	return rows
}

// ---------------------------------------------------------------------------
// 3. Retry amplification across layers
// ---------------------------------------------------------------------------

// AmplificationRow is one chain configuration.
type AmplificationRow struct {
	Name                 string  `json:"name"`
	Layers               int     `json:"layers"`
	BottomPerRequestDown float64 `json:"bottom_attempts_per_request_when_down"`
	SuccessPctFlaky      float64 `json:"success_pct_when_bottom_fails_10pct"`
	BottomPerRequestFlky float64 `json:"bottom_attempts_per_request_when_flaky"`
}

func chainLayers(n int, attempts func(i int) int, budget bool, pushback bool) []retry.Layer {
	layers := make([]retry.Layer, n)
	for i := range layers {
		p := &retry.Policy{MaxAttempts: attempts(i), Sleep: retry.NoSleep}
		if budget {
			p.Budget = retry.NewBudget(0.1, 10, 0)
		}
		layers[i] = retry.Layer{Policy: p, Pushback: pushback}
	}
	return layers
}

// RetryAmplification sends 1,000 user requests through chains of services,
// first with the bottom service down, then with it failing 10% of calls
// at random, and counts the calls that reach the bottom.
func RetryAmplification() map[string]any {
	type cfg struct {
		name   string
		layers func() []retry.Layer
		n      int
	}
	three := func(int) int { return 3 }
	var cfgs []cfg
	for n := 1; n <= 5; n++ {
		n := n
		cfgs = append(cfgs, cfg{fmt.Sprintf("%d layer(s), 3 attempts each", n), func() []retry.Layer { return chainLayers(n, three, false, false) }, n})
	}
	cfgs = append(cfgs,
		cfg{"3 layers, retry only at the top", func() []retry.Layer {
			return chainLayers(3, func(i int) int {
				if i == 0 {
					return 3
				}
				return 1
			}, false, false)
		}, 3},
		cfg{"3 layers, 10% retry budget per layer", func() []retry.Layer { return chainLayers(3, three, true, false) }, 3},
		cfg{"3 layers, push-back when a layer gives up", func() []retry.Layer { return chainLayers(3, three, false, true) }, 3},
	)
	const requests = 1000
	var rows []AmplificationRow
	for _, c := range cfgs {
		row := AmplificationRow{Name: c.name, Layers: c.n}
		// Bottom down.
		layers := c.layers()
		calls := 0
		down := func() retry.Attempt { calls++; return retry.Attempt{Status: 503} }
		for i := 0; i < requests; i++ {
			retry.CallChain(context.Background(), layers, down)
		}
		row.BottomPerRequestDown = r2(float64(calls) / requests)
		// Bottom failing 10% at random (fresh layers, fresh budgets).
		layers = c.layers()
		calls = 0
		rng := retry.NewRand(99)
		flaky := func() retry.Attempt {
			calls++
			if rng.Int64N(10) == 0 {
				return retry.Attempt{Status: 503}
			}
			return retry.Attempt{Status: 200}
		}
		ok := 0
		for i := 0; i < requests; i++ {
			if a := retry.CallChain(context.Background(), layers, flaky); a.Status == 200 {
				ok++
			}
		}
		row.SuccessPctFlaky = r2(100 * float64(ok) / requests)
		row.BottomPerRequestFlky = r2(float64(calls) / requests)
		rows = append(rows, row)
	}
	return map[string]any{"requests": requests, "rows": rows}
}

// ---------------------------------------------------------------------------
// 4. Thundering herd
// ---------------------------------------------------------------------------

// ThunderingHerd: 1,000 clients fail at the same instant and retry.
func ThunderingHerd() map[string]any {
	return map[string]any{
		"clients": 1000, "capacity_per_10ms": 20, "max_attempts": 10, "base_ms": 100, "cap_ms": 5000,
		"results": sim.RunHerds(sim.HerdConfigs()),
	}
}

// ---------------------------------------------------------------------------
// 5. Hedged requests
// ---------------------------------------------------------------------------

// HedgeRow is one hedging configuration.
type HedgeRow struct {
	Name          string  `json:"name"`
	DelayMs       float64 `json:"final_hedge_delay_ms"`
	P50Ms         float64 `json:"p50_ms"`
	P95Ms         float64 `json:"p95_ms"`
	P99Ms         float64 `json:"p99_ms"`
	P999Ms        float64 `json:"p999_ms"`
	ExtraRequests float64 `json:"extra_requests_pct"`
}

// serviceTime draws one replica's latency: usually 8 to 14 ms, sometimes
// 20 to 50 ms (a busy replica), rarely 200 to 500 ms (a GC pause, a slow
// disk). Each replica draws independently, which is why a hedge helps.
func serviceTime(rng retry.Rand) time.Duration {
	u := rng.Int64N(1000)
	switch {
	case u < 900:
		return 8*time.Millisecond + time.Duration(rng.Int64N(int64(6*time.Millisecond)))
	case u < 980:
		return 20*time.Millisecond + time.Duration(rng.Int64N(int64(30*time.Millisecond)))
	default:
		return 200*time.Millisecond + time.Duration(rng.Int64N(int64(300*time.Millisecond)))
	}
}

// HedgedRequests sends 20,000 requests with no hedging and with a hedge
// after the p50, p90, p95 and p99 of the last 1,000 latencies (the first
// 1,000 requests are never hedged and only teach the tracker; the delay is
// refreshed every 50 requests).
func HedgedRequests() map[string]any {
	const n, warm = 20000, 1000
	var rows []HedgeRow
	for _, q := range []float64{0, 0.5, 0.9, 0.95, 0.99} {
		rng := retry.NewRand(5)
		h := &retry.Hedger{Tracker: retry.NewLatencyTracker(1000), Quantile: q, MinDelay: time.Millisecond}
		var lat []float64
		hedges := 0
		delay := h.Delay()
		for i := 0; i < n; i++ {
			if i%50 == 0 {
				delay = h.Delay() // a real client would refresh it every few hundred milliseconds
			}
			primary, backup := serviceTime(rng), serviceTime(rng)
			l, hedged := primary, false
			if q > 0 && i >= warm {
				l, hedged = retry.HedgedLatency(primary, backup, delay)
			}
			h.Tracker.Observe(l)
			if i < warm {
				continue
			}
			if hedged {
				hedges++
			}
			lat = append(lat, float64(l)/float64(time.Millisecond))
		}
		name := "no hedging"
		if q > 0 {
			name = fmt.Sprintf("hedge after p%g", q*100)
		}
		row := HedgeRow{Name: name, P50Ms: pct(lat, 50), P95Ms: pct(lat, 95), P99Ms: pct(lat, 99), P999Ms: pct(lat, 99.9),
			ExtraRequests: r2(100 * float64(hedges) / float64(n-warm))}
		if q > 0 {
			row.DelayMs = msf(h.Delay())
		}
		rows = append(rows, row)
	}
	return map[string]any{"requests": n - warm, "rows": rows}
}

func pct(samples []float64, p float64) float64 {
	return r2(retry.Percentile(append([]float64(nil), samples...), p))
}

// ---------------------------------------------------------------------------
// 6. The outage simulation (also the first half of make load-test)
// ---------------------------------------------------------------------------

// LoadTestSimulation runs the outage simulation for every policy.
func LoadTestSimulation() map[string]any {
	cfg := sim.DefaultOutage("", nil)
	return map[string]any{
		"workload": map[string]any{
			"clients": cfg.Clients, "rate_per_client": cfg.RatePerClient, "normal_rps": float64(cfg.Clients) * cfg.RatePerClient,
			"capacity_rps": cfg.Capacity, "reject_cost": cfg.RejectCost, "down_s": cfg.DownAt.Seconds(), "up_s": cfg.UpAt.Seconds(),
			"warm_up_s": cfg.WarmUp.Seconds(), "warm_floor": cfg.WarmFloor, "deadline_s": cfg.Deadline.Seconds(),
			"attempts": sim.OutageAttempts, "base_ms": sim.OutageBase.Milliseconds(), "cap_ms": sim.OutageCap.Milliseconds(),
		},
		"results":    sim.RunOutages(sim.OutagePolicies()),
		"metastable": sim.RunOutages(sim.MetastablePolicies()),
	}
}
