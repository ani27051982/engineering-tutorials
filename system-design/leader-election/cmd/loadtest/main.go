// Command loadtest runs both halves of make load-test:
//
//  1. a deterministic simulation on a virtual clock (internal/sim) that
//     drives the real Raft code with a client workload: 1,000 writes/s for
//     30 s on 3, 5 and 7 nodes, then the same with 5% message loss and the
//     leader crashed 10 s in. It prints commits/s, error rate, p50/p95/p99
//     commit latency, write downtime after the crash and messages per
//     commit. The same numbers are in
//     tests/regression/golden/load_test_simulation.json and checked by a
//     test.
//
//  2. a short real HTTP run: three nodes ticking in real time (1 ms per
//     tick), one HTTP server each on a random loopback port, -clients
//     concurrent writers and -requests PUTs. It prints req/s and latency
//     percentiles (machine dependent) and fails only if a write was lost,
//     a read returned the wrong value, the nodes disagree, or /metrics do
//     not add up.
//
//     go run ./cmd/loadtest                  # or: make load-test
//     go run ./cmd/loadtest -requests 10000  # a longer real run
//
// Author: Animesh Kumar Dubey
package main

import (
	"flag"
	"fmt"
	"os"

	"tutorials/system-design/leader-election/internal/sim"
)

func main() {
	clients := flag.Int("clients", 16, "concurrent clients in the real HTTP run")
	requests := flag.Int("requests", 3000, "writes in the real HTTP run")
	flag.Parse()

	fmt.Println("== 1. deterministic simulation (virtual clock, 1 tick = 1 ms, same numbers every run)")
	fmt.Println("workload: 1,000 writes/s Poisson for 30 s over 1,000 keys; election timeout 150-300 ms, heartbeat 50 ms,")
	fmt.Println("network 1-3 ms one way; clients retry with jittered backoff (same Client/Seq), give up after 2 s")
	fmt.Print(sim.Table(sim.RunAll(sim.Configs())))
	fmt.Println()

	fmt.Printf("== 2. real HTTP run: 3 nodes ticking every 1 ms, %d clients, %d writes through the leader on 127.0.0.1 (numbers depend on this machine)\n", *clients, *requests)
	res, err := sim.RunHTTP(*clients, *requests, nil)
	if err != nil {
		fmt.Fprintln(os.Stderr, "load test failed:", err)
		os.Exit(1)
	}
	fmt.Printf("%d writes in %.2fs: %.0f writes/s, p50 %.2f ms, p95 %.2f ms, p99 %.2f ms, retries %d, errors %d\n",
		res.Requests, res.Elapsed.Seconds(), res.RPS, res.P50Ms, res.P95Ms, res.P99Ms, res.Retries, res.Errors)
	fmt.Printf("keys per node %v, commit index per node %v, %d linearizable reads checked, %d mismatches; /metrics put 200s = %.0f\n",
		res.KeysOnEveryNode, res.CommitIndexes, res.ReadsChecked, res.ReadMismatches, res.OKCounted)
	if err := res.Check(); err != nil {
		fmt.Fprintln(os.Stderr, "load test failed:", err)
		os.Exit(1)
	}
	fmt.Println("OK: every write acknowledged once, readable, identical on all nodes, and counted by /metrics")
}
