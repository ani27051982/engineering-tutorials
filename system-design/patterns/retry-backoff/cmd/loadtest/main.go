// Command loadtest runs both halves of make load-test:
//
//  1. deterministic simulations on a virtual clock (internal/sim) that
//     drive the real retry.Policy, backoffs and budgets: the outage
//     (a server with fixed capacity down for 10 s, 50 clients, five retry
//     configurations), the metastable variant with 8 attempts, and the
//     thundering herd (1,000 clients failing at the same instant). The same
//     numbers are in tests/regression/golden/load_test_simulation.json and
//     thundering_herd.json and checked by a test.
//
//  2. a short real HTTP run: the demo server on a random loopback port,
//     -clients concurrent clients with the retrying client and -requests
//     requests, every 10th first try failing with 503. It prints req/s and
//     latency percentiles (machine dependent) and fails only if a request
//     failed or the client and server metrics do not add up.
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

	"tutorials/system-design/patterns/retry-backoff/internal/sim"
)

func main() {
	clients := flag.Int("clients", 16, "concurrent clients in the real HTTP run")
	requests := flag.Int("requests", 4000, "requests in the real HTTP run")
	flag.Parse()

	cfg := sim.DefaultOutage("", nil)
	fmt.Println("== 1a. outage simulation (virtual clock, same numbers every run)")
	fmt.Printf("workload: %d clients x %.0f req/s = %.0f req/s (normal load), server capacity %.0f req/s, a 503 costs %.0f%% of a request;\n",
		cfg.Clients, cfg.RatePerClient, float64(cfg.Clients)*cfg.RatePerClient, cfg.Capacity, cfg.RejectCost*100)
	fmt.Printf("server down from %.0f s to %.0f s, back with %.0f%% capacity rising to 100%% over %.0f s; %.0f s of new requests, %.0f s deadline;\n",
		cfg.DownAt.Seconds(), cfg.UpAt.Seconds(), cfg.WarmFloor*100, cfg.WarmUp.Seconds(), cfg.Duration.Seconds(), cfg.Deadline.Seconds())
	fmt.Printf("retrying configurations: %d attempts, backoff base %v, cap %v; budget 10%% of requests per client\n",
		sim.OutageAttempts, sim.OutageBase, sim.OutageCap)
	fmt.Print(sim.OutageTable(sim.RunOutages(sim.OutagePolicies())))
	fmt.Println()
	fmt.Println("== 1b. the same outage with 8 attempts: a metastable failure without a budget")
	fmt.Print(sim.OutageTable(sim.RunOutages(sim.MetastablePolicies())))
	fmt.Println()
	fmt.Println("== 1c. thundering herd: 1,000 clients fail at t = 0, server serves 20 per 10 ms, 10 attempts, base 100 ms, cap 5 s")
	fmt.Print(sim.HerdTable(sim.RunHerds(sim.HerdConfigs())))
	fmt.Println()

	fmt.Printf("== 2. real HTTP run: %d clients, %d requests to GET /work on 127.0.0.1, every 10th first try answers 503 (numbers depend on this machine)\n", *clients, *requests)
	res, err := sim.RunHTTP(*clients, *requests)
	if err != nil {
		fmt.Fprintln(os.Stderr, "load test failed:", err)
		os.Exit(1)
	}
	fmt.Printf("%d requests in %.2fs: %.0f req/s, p50 %.2f ms, p95 %.2f ms, p99 %.2f ms, errors %d\n",
		res.Requests, res.Elapsed.Seconds(), res.RPS, res.P50Ms, res.P95Ms, res.P99Ms, res.Errors)
	fmt.Printf("/metrics: client attempts %.0f, client retries %.0f, server requests %.0f, server 503s %.0f, server saw retries %.0f\n",
		res.ClientAttempts, res.ClientRetries, res.ServerRequests, res.Server503, res.ServerRetried)
	if err := res.Check(); err != nil {
		fmt.Fprintln(os.Stderr, "load test failed:", err)
		os.Exit(1)
	}
	fmt.Println("OK: no errors, and the client's and the server's metrics agree on every attempt and retry")
}
