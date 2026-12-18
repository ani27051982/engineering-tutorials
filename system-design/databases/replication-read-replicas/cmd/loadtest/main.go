// Command loadtest runs both halves of make load-test:
//
//  1. a deterministic simulation on a virtual clock (internal/sim) that
//     drives the real cluster with a modelled workload: write latency per
//     commit mode with 1, 3 and 7 replicas; read throughput as replicas are
//     added; stale reads per routing policy; and a primary crash under load
//     (writes lost, failover time). The same numbers are in
//     tests/regression/golden/*_simulation.json and checked by a test.
//
//  2. a short real HTTP run per commit mode: the service on a random
//     loopback port, -clients concurrent sessions of -requests requests
//     each (a third PUTs, the rest GETs with consistency=session or any). It
//     prints req/s and latency percentiles (machine dependent) and fails only
//     if a request failed, a session read went back in time or missed its
//     own write, or the metrics do not add up.
//
//     go run ./cmd/loadtest                   # or: make load-test
//     go run ./cmd/loadtest -requests 2000    # a longer real run
//
// Author: Animesh Kumar Dubey
package main

import (
	"flag"
	"fmt"
	"os"

	repl "tutorials/system-design/databases/replication-read-replicas"
	"tutorials/system-design/databases/replication-read-replicas/internal/sim"
)

func main() {
	clients := flag.Int("clients", 16, "concurrent sessions in the real HTTP run")
	requests := flag.Int("requests", 250, "requests per session per mode in the real HTTP run")
	flag.Parse()

	fmt.Println("== 1. deterministic simulation (virtual clock, same numbers every run)")
	fmt.Printf("node: %d workers, %v per read, %v CPU per write, reads shed after %v in queue; WAL fsync 0.5 ms (primary), 0.2 ms (replica)\n",
		sim.DefaultCapacity.Workers, sim.DefaultCapacity.ReadCost, sim.DefaultCapacity.WriteCost, sim.DefaultCapacity.MaxQueue)
	w := sim.WriteHeavy
	fmt.Printf("\nwrite latency: %s mix, %.0f ops/s, %.0f%% writes, %d keys (Zipf %.1f), %v measured; replicas over 3 zones\n",
		w.Name, w.OpsPerSec, 100*w.WriteFrac, w.Keys, w.ZipfS, w.Duration)
	fmt.Print(sim.Table(sim.RunAll(w, sim.WriteLatencySetups()), "write"))
	w = sim.ReadHeavy
	fmt.Printf("\nread scaling: %s mix, %.0f ops/s, %.0f%% writes, lag-aware router\n", w.Name, w.OpsPerSec, 100*w.WriteFrac)
	fmt.Print(sim.Table(sim.RunAll(w, sim.ReadScalingSetups()), "read"))
	w = sim.RoutingMix
	fmt.Printf("\nrouting: %.0f ops/s, %.0f%% writes, %d hot keys, %d sessions re-reading their writes; replica-1 same zone,\n",
		w.OpsPerSec, 100*w.WriteFrac, w.Keys, w.Sessions)
	fmt.Println("replica-2 another zone applying 5 ms late, replica-3 another region (about 37 ms behind)")
	fmt.Print(sim.Table(sim.RunAll(w, sim.RoutingSetups()), "routing"))
	w = sim.FailoverMix
	fmt.Printf("\nfailover: %.0f ops/s, %.0f%% writes, the primary crashes 1 s in; clients retry refused writes with jittered backoff\n",
		w.OpsPerSec, 100*w.WriteFrac)
	fmt.Print(sim.Table(sim.RunAll(w, sim.FailoverSetups()), "failover"))

	fmt.Printf("\n== 2. real HTTP run: %d sessions x %d requests per mode on 127.0.0.1, 1 primary + 3 replicas (numbers depend on this machine)\n",
		*clients, *requests)
	failed := false
	for _, m := range repl.Modes {
		res, err := sim.RunHTTP(m, *clients, *requests)
		if err != nil {
			fmt.Fprintln(os.Stderr, "load test failed:", err)
			os.Exit(1)
		}
		fmt.Printf("%-9s %5d requests in %.2fs: %6.0f req/s, p50 %.2f ms, p95 %.2f ms, p99 %.2f ms, errors %d, non-200 %d\n",
			res.Mode, res.Requests, res.Elapsed.Seconds(), res.RPS, res.P50Ms, res.P95Ms, res.P99Ms, res.Errors, res.Non2xx)
		fmt.Printf("%-9s PUT %d = commits %.0f; GET %d = reads %.0f (", "", res.Puts, res.Committed, res.Gets, res.ReadsCounted)
		for i, k := range sim.SortedKeys(res.ServedBy) {
			if i > 0 {
				fmt.Print(", ")
			}
			fmt.Printf("%s %d", k, res.ServedBy[k])
		}
		fmt.Printf("); session violations: read-your-writes %d, monotonic %d\n", res.RYWViolations, res.MonoViolations)
		if err := res.Check(); err != nil {
			fmt.Fprintln(os.Stderr, "load test failed:", err)
			failed = true
		}
	}
	if failed {
		os.Exit(1)
	}
	fmt.Println("OK: every request answered, session reads never went back in time, and the metrics add up in every mode")
}
