// Command demo prints every worked example of the lesson and then runs the
// client/server pair over real HTTP on 127.0.0.1, checking each result. It
// finishes on its own in a few seconds and exits with status 1 if any
// check fails, so make run-all can rely on it.
//
//	go run ./cmd/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"time"

	retry "tutorials/system-design/patterns/retry-backoff"
	"tutorials/system-design/patterns/retry-backoff/internal/scenarios"
	"tutorials/system-design/patterns/retry-backoff/internal/sim"
)

var failed bool

func check(ok bool, format string, args ...any) {
	status := "ok  "
	if !ok {
		status, failed = "FAIL", true
	}
	fmt.Printf("  [%s] %s\n", status, fmt.Sprintf(format, args...))
}

func main() {
	examples()
	live()
	if failed {
		fmt.Println("\nsome checks failed")
		os.Exit(1)
	}
	fmt.Println("\nall checks passed")
}

func examples() {
	fmt.Println("== Example 1: backoff policies (base 100 ms, cap 2 s), delays before retries 1..8 in ms")
	bp := scenarios.BackoffPolicies()
	for _, r := range bp["policies"].([]scenarios.PolicyRow) {
		fmt.Printf("  %-20s %v  (retry 5: mean %.0f ms, spread %.0f ms)\n", r.Name, r.DelaysMs, r.MeanRetry5Ms, r.SpreadRetry5)
	}
	fmt.Println("  deadline 1 s, 300 ms per try, server never answers:")
	for _, s := range bp["deadline"].(map[string]any)["steps"].([]scenarios.DeadlineStep) {
		fmt.Printf("    attempt %d at %4.0f ms, timeout %3.0f ms, ends %4.0f ms: %s\n", s.Attempt, s.StartMs, s.TimeoutMs, s.EndMs, s.Then)
	}

	fmt.Println("\n== Example 2: which failures are retried (3 attempts, 100 ms fixed backoff)")
	for _, r := range scenarios.RetryableErrors() {
		d := r.Decision
		if d == "retry" {
			d = fmt.Sprintf("retry after %.0f ms", r.DelayMs)
		}
		fmt.Printf("  %-44s %-6s -> %s\n", r.Case, r.Method, d)
	}

	fmt.Println("\n== Example 3: retry amplification (1,000 user requests, bottom service down / failing 10%)")
	amp := scenarios.RetryAmplification()
	for _, r := range amp["rows"].([]scenarios.AmplificationRow) {
		fmt.Printf("  %-44s %7.2f calls per request when down, %6.2f%% success when flaky\n", r.Name, r.BottomPerRequestDown, r.SuccessPctFlaky)
	}

	fmt.Println("\n== Example 4: thundering herd")
	fmt.Print(indent(sim.HerdTable(sim.RunHerds(sim.HerdConfigs()))))

	fmt.Println("\n== Example 5: hedged requests (19,000 requests, two replicas)")
	for _, r := range scenarios.HedgedRequests()["rows"].([]scenarios.HedgeRow) {
		fmt.Printf("  %-18s p50 %6.2f  p95 %6.2f  p99 %6.2f  p99.9 %6.2f ms, %5.2f%% extra requests\n", r.Name, r.P50Ms, r.P95Ms, r.P99Ms, r.P999Ms, r.ExtraRequests)
	}

	fmt.Println("\n== Example 6: a 10 s outage, 50 clients, five retry configurations (virtual clock)")
	fmt.Print(indent(sim.OutageTable(sim.RunOutages(sim.OutagePolicies()))))
}

func indent(s string) string {
	return "  " + strings.ReplaceAll(strings.TrimRight(s, "\n"), "\n", "\n  ") + "\n"
}

func live() {
	fmt.Println("\n== Live: the client/server pair over real HTTP on 127.0.0.1")
	reg := retry.NewRegistry()
	srv := retry.NewServer(retry.ServerConfig{Registry: reg})
	ts := httptest.NewServer(srv.Handler())
	defer ts.Close()
	var slept []time.Duration
	client := &retry.Client{
		// No keep-alive, so Go's own transport never retries a reset
		// connection behind our back (see the README) and the counts are exact.
		HTTP:    &http.Client{Transport: &http.Transport{DisableKeepAlives: true}},
		Metrics: retry.NewClientMetrics(reg, nil),
		Policy: &retry.Policy{MaxAttempts: 4, Backoff: retry.FullJitter{Base: 10 * time.Millisecond, Cap: 100 * time.Millisecond},
			Rand: retry.NewRand(1), Sleep: func(_ context.Context, d time.Duration) error { slept = append(slept, d); return nil }},
	}
	ctx := context.Background()
	do := func(method, path, key string) retry.Response {
		h := http.Header{}
		if key != "" {
			h.Set(retry.IdempotencyKeyHeader, key)
		}
		var body []byte
		if method == "POST" {
			body = []byte(`{"item":"book"}`)
		}
		resp, _ := client.Do(ctx, nil, method, ts.URL+path, body, h)
		return resp
	}

	srv.Inject(retry.Fault{Mode: "503", Count: 2})
	r := do("GET", "/work", "")
	check(r.Status == 200 && r.Result.Attempts == 3, "GET /work after two 503s: status %d in %d attempts", r.Status, r.Result.Attempts)

	srv.Inject(retry.Fault{Mode: "503", Count: 1, RetryAfter: 2})
	slept = nil
	r = do("GET", "/work", "")
	check(r.Status == 200 && len(slept) == 1 && slept[0] == 2*time.Second, "503 with Retry-After: 2 made the client wait %v", slept)

	srv.Inject(retry.Fault{Mode: "reset", Count: 1})
	r = do("GET", "/work", "")
	check(r.Status == 200 && r.Result.Verdicts[0].Reason == "connection_reset", "a reset connection is retried for a GET (%s)", r.Result.Verdicts[0].Reason)

	before := srv.Orders()
	srv.Inject(retry.Fault{Mode: "after-commit", Count: 1})
	r = do("POST", "/orders", "")
	check(r.Status == 503 && r.Result.Attempts == 1 && srv.Orders()-before == 1,
		"POST without a key, reply lost after commit: not retried, client sees %d, %d order created", r.Status, srv.Orders()-before)

	before = srv.Orders()
	srv.Inject(retry.Fault{Mode: "after-commit", Count: 1})
	r = do("POST", "/orders", "order-42")
	check(r.Status == 201 && r.Result.Attempts == 2 && srv.Orders()-before == 1 && r.Header.Get("Idempotent-Replayed") == "true",
		"POST with Idempotency-Key: retried, client sees %d, %d order created, answer replayed", r.Status, srv.Orders()-before)

	srv.Inject(retry.Fault{Mode: "503", Count: 1, Pushback: true})
	r = do("GET", "/work", "")
	check(r.Status == 503 && r.Result.StopReason == retry.StopPushback, "503 with X-Retry-Pushback-Ms: -1 is not retried (%s)", r.Result.StopReason)
	srv.Clear()

	// A three-layer chain over HTTP: every layer makes 3 attempts.
	for _, pushback := range []bool{false, true} {
		calls := chain(pushback)
		want := 27
		if pushback {
			want = 3
		}
		check(calls == want, "3 HTTP layers x 3 attempts, bottom down, push-back %v: %d calls reached the bottom", pushback, calls)
	}

	m := sim.ParseMetrics(reg.String())
	check(m.Sum("retry_client_attempts_total", "") == m.Sum("retry_server_requests_total", ""),
		"/metrics: client attempts %.0f = server requests %.0f, client retries %.0f",
		m.Sum("retry_client_attempts_total", ""), m.Sum("retry_server_requests_total", ""), m.Sum("retry_client_retries_total", ""))
}

// chain runs three HTTP services in a row in front of a bottom service
// that always answers 503, and returns the calls the bottom received.
func chain(pushback bool) int {
	bottom := retry.NewServer(retry.ServerConfig{})
	bottom.Inject(retry.Fault{Mode: "503"})
	next := httptest.NewServer(bottom.Handler())
	defer next.Close()
	url := next.URL + "/work"
	for i := 0; i < 3; i++ {
		c := &retry.Client{HTTP: &http.Client{Transport: &http.Transport{DisableKeepAlives: true}},
			Policy: &retry.Policy{MaxAttempts: 3, Sleep: retry.NoSleep}}
		layer := httptest.NewServer(retry.LayerHandler(c, url, pushback))
		defer layer.Close()
		url = layer.URL + "/"
	}
	resp, err := http.Get(url)
	if err == nil {
		resp.Body.Close()
	}
	return int(bottom.Metrics.Requests.Total())
}
