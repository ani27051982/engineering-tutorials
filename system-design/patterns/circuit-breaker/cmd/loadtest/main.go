// Command loadtest runs both halves of make load-test:
//
//  1. a deterministic simulation on a virtual clock (internal/sim) that
//     drives the real Breaker, RetryBudget and Backoff with a modelled
//     outage (a dependency that goes slow, then fails, then browns out,
//     then recovers) for 1, 10 and 100 client instances, each with no
//     breaker, a count window or a time window; then retries with and
//     without a budget, and fixed versus exponential open durations. The
//     same numbers are in tests/regression/golden/*_simulation.json and
//     checked by a test.
//
//  2. a short real HTTP run: the service and its fake downstream on random
//     loopback ports, -clients concurrent clients and -requests requests,
//     with the downstream failing for the second quarter of the run. It
//     prints req/s and latency percentiles (machine dependent) and fails
//     only if a caller did not get a 200 or the metrics do not add up.
//
//     go run ./cmd/loadtest                  # or: make load-test
//     go run ./cmd/loadtest -requests 20000  # a longer real run
//
// Author: Animesh Kumar Dubey
package main

import (
	"flag"
	"fmt"
	"os"

	"tutorials/system-design/patterns/circuit-breaker/internal/sim"
)

func main() {
	clients := flag.Int("clients", 16, "concurrent clients in the real HTTP run")
	requests := flag.Int("requests", 4000, "requests in the real HTTP run")
	flag.Parse()

	w := sim.Workload()
	fmt.Println("== 1. deterministic simulation (virtual clock, same numbers every run)")
	fmt.Println("workload: 1,000 req/s Poisson for 60 s, spread round robin over the client instances; 1 s timeout per attempt")
	fmt.Println("dependency: 0-10 s healthy (~20 ms), 10-20 s slow (>= 1.5 s, so every call times out), 20-30 s failing (503 in ~5 ms),")
	fmt.Println("            30-40 s brownout (capacity 400 calls/s, calls beyond it fail), 40-60 s healthy")
	fmt.Println("breaker:", w["breaker"])
	fmt.Println("columns: success = calls answered by the dependency; dep calls/s = load on the dependency during the outage (10-40 s);")
	fmt.Println("open at = first open after the outage began; recover = time after 40 s until every later 0.5 s has >= 95% success;")
	fmt.Println("in-flight = calls waiting on the dependency, averaged over the outage (goroutines that pile up)")
	fmt.Print(sim.Table(sim.RunAll(sim.BreakerComparison()), false))
	fmt.Println()
	fmt.Println("retries (10 instances, count windows): the breaker around each attempt, with and without a retry budget")
	fmt.Print(sim.Table(sim.RunAll(sim.RetryComparison()), true))
	fmt.Println()
	fmt.Println("open duration (10 instances, count windows, 90 s outage, mean of 8 seeds): probes cost load, long opens cost recovery")
	var open []sim.Result
	for _, c := range sim.OpenDurationComparison() {
		open = append(open, sim.RunAveraged(c, sim.OpenDurationSeeds))
	}
	fmt.Print(sim.Table(open, false))
	fmt.Println()

	fmt.Printf("== 2. real HTTP run: %d clients, %d requests to GET /price/{sku} on 127.0.0.1 (numbers depend on this machine)\n", *clients, *requests)
	fmt.Println("the downstream's /price answers 503 from request 25% to 50% of the run")
	res, err := sim.RunHTTP(*clients, *requests)
	if err != nil {
		fmt.Fprintln(os.Stderr, "load test failed:", err)
		os.Exit(1)
	}
	fmt.Printf("%d requests in %.2fs: %.0f req/s, p50 %.2f ms, p95 %.2f ms, p99 %.2f ms, non-200 %d, errors %d\n",
		res.Requests, res.Elapsed.Seconds(), res.RPS, res.P50Ms, res.P95Ms, res.P99Ms, res.Non200, res.Errors)
	fmt.Print("answered from:")
	for _, k := range sim.SortedKeys(res.BySource) {
		fmt.Printf(" %s=%d", k, res.BySource[k])
	}
	fmt.Printf("; breaker opened %.0f times, rejected %.0f calls; downstream received %d calls = %.0f permitted by the breaker\n",
		res.Opens, res.Rejected, res.DownstreamCalls, res.Permitted)
	if err := res.Check(); err != nil {
		fmt.Fprintln(os.Stderr, "load test failed:", err)
		os.Exit(1)
	}
	fmt.Println("OK: every request got a 200 and the metrics add up")
}
