// Command loadtest runs both halves of make load-test:
//
//  1. a deterministic simulation on a virtual clock (internal/sim) that
//     drives the real Instance, Store and LeaseService: 100 app instances,
//     20,000 req/s, 1,000 hot keys that all expire together, 200 ms per
//     recompute, compared across every protection; then singleflight
//     against the lease as the fleet grows and the lock service slows
//     down; then a full cache flush and a planned cut-over to a new
//     cluster. The same numbers are in tests/regression/golden/*_simulation.json
//     and checked by a test.
//
//  2. a short real HTTP run per mode: the service on a random loopback
//     port, -clients concurrent clients and -requests requests, with a
//     20 ms TTL so keys expire again and again. It prints req/s and
//     latency percentiles (machine dependent) and fails only if a request
//     did not get a 200 or the metrics do not add up.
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

	"tutorials/system-design/caching-layers/stampede-protection/internal/sim"
)

func main() {
	clients := flag.Int("clients", 16, "concurrent clients in the real HTTP run")
	requests := flag.Int("requests", 4000, "requests per mode in the real HTTP run")
	flag.Parse()

	w := sim.Workload()
	fmt.Println("== 1. deterministic simulation (virtual clock, same numbers every run)")
	fmt.Printf("fleet: %v app instances, %v req/s Poisson, %v hot keys (%v), every key written at t = 0 with TTL %v s, %v s\n",
		w["instances"], w["requests_per_s"], w["hot_keys"], w["key_popularity"], w["ttl_s"], w["duration_s"])
	fmt.Printf("database: %v ms per recompute, %v connections (at most %v recomputes/s; more queue); cache round trip %v ms, lock %v ms\n",
		w["recompute_ms"], w["db_connections"], w["db_max_qps"], w["cache_rtt_ms"], w["lock_rtt_ms"])
	fmt.Println("columns: peak DB/s = queries sent to the database in the busiest 100 ms, per second; max queue = queries waiting")
	fmt.Println("for a connection; stale = answers past the soft TTL; recomp/exp = database loads per key refill (max/exp: worst key)")
	fmt.Print(sim.Table(sim.RunAll(sim.ModeComparison()), "main"))
	fmt.Println()
	fmt.Println("across the fleet (first expiry wave, 14 s): singleflight is per instance, the lease is per key; a slow lock service")
	fmt.Print(sim.Table(sim.RunAll(sim.InstanceComparison()), "instances"))
	fmt.Println()
	fmt.Println("full cache flush at 3 s (TTL 60 s), and a planned cut-over to a new empty cluster at 3 s (12 s);")
	fmt.Println("recover = time until every later 100 ms answers >= 99% of requests from the cache")
	fmt.Print(sim.Table(sim.RunAll(sim.FlushComparison()), "flush"))
	fmt.Println()

	fmt.Printf("== 2. real HTTP run: %d clients, %d requests per mode to GET /items/{key} on 127.0.0.1 (numbers depend on this machine)\n", *clients, *requests)
	fmt.Println("4 app instances in one process, TTL 20 ms, database read 5 ms; half the requests hit one key")
	failed := false
	for _, mode := range sim.HTTPModes {
		res, err := sim.RunHTTP(mode, *clients, *requests)
		if err != nil {
			fmt.Fprintln(os.Stderr, "load test failed:", err)
			os.Exit(1)
		}
		fmt.Printf("%-12s %5d requests in %.2fs: %6.0f req/s, p50 %.2f ms, p95 %.2f ms, p99 %.2f ms, non-200 %d, errors %d\n",
			mode, res.Requests, res.Elapsed.Seconds(), res.RPS, res.P50Ms, res.P95Ms, res.P99Ms, res.Non200, res.Errors)
		fmt.Printf("%-12s db queries %d (peak %d at once) = recomputes %.0f; waited %.0f; answers:", "", res.DBQueries, res.DBPeak,
			res.Recomputes, res.WaitersTotal)
		for _, k := range sim.SortedKeys(res.BySource) {
			fmt.Printf(" %s=%d", k, res.BySource[k])
		}
		fmt.Println()
		if err := res.Check(); err != nil {
			fmt.Fprintln(os.Stderr, "load test failed:", err)
			failed = true
		}
	}
	if failed {
		os.Exit(1)
	}
	fmt.Println("OK: every request got a 200 and the metrics add up in every mode")
}
