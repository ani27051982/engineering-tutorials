// Command loadtest runs both halves of make load-test:
//
//  1. a deterministic simulation on a virtual clock (internal/sim) that
//     drives the real Ring, BoundedLoad, Rendezvous, Jump, TopK and
//     SaltedKey code with a Zipf workload while a node joins and another
//     crashes, printing goodput, error rate, p50/p95/p99, load balance
//     (max/mean) and keys moved for each scheme, then a hot-key
//     comparison. The same numbers are in
//     tests/regression/golden/load_test_simulation.json and
//     hot_key_simulation.json and are checked by a test.
//
//  2. a short real HTTP run: the router on a random loopback port,
//     -clients concurrent clients and -requests lookups. It prints req/s
//     and latency percentiles (machine dependent) and fails only if a
//     request failed, an answer disagreed with an embedded ring, or the
//     router's /metrics do not add up.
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

	"tutorials/system-design/consistent-hashing/internal/sim"
)

func main() {
	clients := flag.Int("clients", 16, "concurrent clients in the real HTTP run")
	requests := flag.Int("requests", 4000, "requests in the real HTTP run")
	flag.Parse()

	fmt.Println("== 1. deterministic simulation (virtual clock, same numbers every run)")
	fmt.Println("workload: 5,500 req/s Poisson for 30 s, 50,000 keys with Zipf exponent 1.1 (the top key is ~14% of traffic);")
	fmt.Println("5 nodes a..e with 4 workers and 2 ms mean service (2,000 req/s each), +10 ms on a cache miss, 250 ms timeout;")
	fmt.Println("node f joins at 10 s (cold cache), node c crashes at 20 s")
	fmt.Print(sim.Table(sim.RunAll(sim.SchemeComparison()), false))
	fmt.Println()
	fmt.Println("hot keys on the same ring (5% writes, no membership changes): four answers to one overloaded node")
	fmt.Print(sim.Table(sim.RunAll(sim.HotKeyComparison()), true))
	fmt.Println()

	fmt.Printf("== 2. real HTTP run: %d clients, %d lookups against the router on 127.0.0.1 (numbers depend on this machine)\n", *clients, *requests)
	res, err := sim.RunHTTP(*clients, *requests)
	if err != nil {
		fmt.Fprintln(os.Stderr, "load test failed:", err)
		os.Exit(1)
	}
	fmt.Printf("%d requests in %.2fs: %.0f req/s, p50 %.2f ms, p95 %.2f ms, p99 %.2f ms, errors %d, wrong owner %d\n",
		res.Requests, res.Elapsed.Seconds(), res.RPS, res.P50Ms, res.P95Ms, res.P99Ms, res.Errors, res.WrongOwner)
	fmt.Printf("/metrics: route requests=%.0f lookups=%.0f histogram count=%.0f; GET /hotkeys top key: %s\n",
		res.RouteRequests, res.Lookups, res.HistCount, res.HottestKey)
	if err := res.Check(); err != nil {
		fmt.Fprintln(os.Stderr, "load test failed:", err)
		os.Exit(1)
	}
	fmt.Println("OK: no errors, every answer matches the ring, and the router's metrics add up to the requests sent")
}
