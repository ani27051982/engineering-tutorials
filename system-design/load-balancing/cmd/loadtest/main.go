// Command loadtest runs both halves of make load-test:
//
//  1. a deterministic simulation on a virtual clock (internal/sim) that
//     drives the real strategies, outlier detector and retry budget with a
//     modelled workload, printing throughput, error rate and p50/p95/p99
//     for round robin, least connections, P2C and P2C with outlier
//     ejection (without and with the success-rate check), then a
//     retry-storm comparison. The same numbers are in
//     load_test_simulation.json and retry_storm_simulation.json under
//     tests/regression/golden and checked by a test.
//
//  2. a short real HTTP run: the proxy on a random loopback port, -clients
//     concurrent clients and -requests requests. It prints req/s and
//     latency percentiles (machine dependent) and fails only if a request
//     failed or the proxy's /metrics do not add up.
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
	"sort"

	"tutorials/system-design/load-balancing/internal/sim"
)

func main() {
	clients := flag.Int("clients", 16, "concurrent clients in the real HTTP run")
	requests := flag.Int("requests", 4000, "requests in the real HTTP run")
	flag.Parse()

	fmt.Println("== 1. deterministic simulation (virtual clock, same numbers every run)")
	fmt.Println("workload: 700 req/s Poisson for 30 s over 6 backends: n1..n4 normal (4 workers, 20 ms mean),")
	fmt.Println("slow (200 ms mean), flaky (6 s up, then 4 s answering 503 to 90% of requests in 2 ms); 1 s timeout")
	fmt.Print(sim.Table(sim.RunAll(sim.StrategyComparison()), false))
	fmt.Println()
	fmt.Println("retries (round robin): when they help (a dead backend) and when they only add load (overload)")
	fmt.Print(sim.Table(sim.RunAll(sim.RetryComparison()), true))
	fmt.Println()

	fmt.Printf("== 2. real HTTP run: %d clients, %d requests through the proxy on 127.0.0.1 (numbers depend on this machine)\n", *clients, *requests)
	res, err := sim.RunHTTP(*clients, *requests)
	if err != nil {
		fmt.Fprintln(os.Stderr, "load test failed:", err)
		os.Exit(1)
	}
	names := make([]string, 0, len(res.ByBackend))
	for k := range res.ByBackend {
		names = append(names, k)
	}
	sort.Strings(names)
	fmt.Printf("%d requests in %.2fs: %.0f req/s, p50 %.2f ms, p95 %.2f ms, p99 %.2f ms, errors %d\n",
		res.Requests, res.Elapsed.Seconds(), res.RPS, res.P50Ms, res.P95Ms, res.P99Ms, res.Errors)
	fmt.Print("served by:")
	for _, n := range names {
		fmt.Printf(" %s=%d", n, res.ByBackend[n])
	}
	fmt.Printf("; /metrics: lb_upstream_requests_total=%.0f lb_request_duration_seconds_count=%.0f\n", res.UpstreamTotal, res.HistogramCount)
	if err := res.Check(); err != nil {
		fmt.Fprintln(os.Stderr, "load test failed:", err)
		os.Exit(1)
	}
	fmt.Println("OK: no errors and the proxy's metrics add up to the requests sent")
}
