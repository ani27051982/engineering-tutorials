// Command loadtest runs both halves of make load-test:
//
//  1. a deterministic simulation on a virtual clock (internal/sim) that
//     drives the real nodes, coordinator, gossip failure detector,
//     replication and cluster client with a modelled workload: Zipf reads
//     at 4,000 per second, 100 updates per second, node n2 crashing at
//     10.05 s and node n5 joining at 25 s. It prints hit ratio, database
//     load, errors, stale reads and p50/p95/p99 for replication factor 1
//     vs 2, sync vs async replication and a cold vs warm join. The same
//     numbers are in tests/regression/golden/load_test_simulation.json and
//     checked by a test.
//
//  2. a short real HTTP run: three nodes in cluster mode on loopback ports
//     chosen by the OS, -clients concurrent clients and -requests
//     cache-aside reads. It prints req/s and latency percentiles (machine
//     dependent) and fails only if a request failed or the nodes'
//     /metrics do not add up.
//
//     go run ./cmd/loadtest                  # or: make load-test
//     go run ./cmd/loadtest -requests 20000  # a longer real run
//     go run ./cmd/loadtest -timeline        # also print the per-second database load
//
// Author: Animesh Kumar Dubey
package main

import (
	"flag"
	"fmt"
	"os"

	"tutorials/system-design/distributed-cache/internal/sim"
)

func main() {
	clients := flag.Int("clients", 16, "concurrent clients in the real HTTP run")
	requests := flag.Int("requests", 4000, "requests in the real HTTP run")
	timeline := flag.Bool("timeline", false, "print database queries per second for every config")
	flag.Parse()

	wl := sim.DefaultWorkload()
	fmt.Println("== 1. deterministic simulation (virtual clock, same numbers every run)")
	fmt.Printf("workload: %d keys, Zipf s=%.1f, %.0f reads/s + %.0f updates/s for %v after a %v warm-up;\n",
		wl.Keys, wl.ZipfS, wl.ReadRate, wl.WriteRate, wl.Duration, wl.WarmUp)
	fmt.Printf("4 nodes of %d MiB; %s crashes at %v, %s joins at %v; database: %.0f queries/s max, %v each;\n",
		wl.NodeMemory>>20, wl.CrashNode, wl.CrashAt, wl.JoinNode, wl.JoinAt, wl.DBCapacity, wl.DBLatency)
	fmt.Printf("cache hop %v, %v timeout on a crashed node, gossip every %v (dead after %v), map refresh every %v\n",
		wl.RTT, wl.Timeout, wl.GossipEvery, wl.DeadAfter, wl.RefreshEvery)
	rs := sim.RunAll()
	fmt.Print(sim.Table(rs))
	fmt.Println("(hit %: cache hits per read; DB peak / join pk: busiest second overall / after the join; errors:")
	fmt.Println(" requests the overloaded database refused; stale: reads older than the database; p50..p99: all")
	fmt.Println(" requests in ms; inv50 / inv p99: the cache invalidation of an update; dead ms: crash to removal)")
	if *timeline {
		for _, r := range rs {
			fmt.Printf("%-23s DB queries per second: %v\n", r.Name, r.DBQPSBySecond)
		}
	}
	fmt.Println()

	fmt.Printf("== 2. real HTTP run: %d clients, %d cache-aside reads against 3 nodes on 127.0.0.1 (numbers depend on this machine)\n", *clients, *requests)
	res, err := sim.RunHTTP(*clients, *requests)
	if err != nil {
		fmt.Fprintln(os.Stderr, "load test failed:", err)
		os.Exit(1)
	}
	fmt.Printf("%d requests in %.2fs: %.0f req/s, p50 %.2f ms, p95 %.2f ms, p99 %.2f ms, errors %d\n",
		res.Requests, res.Elapsed.Seconds(), res.RPS, res.P50Ms, res.P95Ms, res.P99Ms, res.Errors)
	fmt.Printf("hits %d, misses filled %d; /metrics: gets %.0f, primary writes %.0f, replicated %.0f\n",
		res.Hits, res.Sets, res.MetricGets, res.MetricWrites, res.MetricReplicated)
	if err := res.Check(); err != nil {
		fmt.Fprintln(os.Stderr, "load test failed:", err)
		os.Exit(1)
	}
	fmt.Println("OK: no errors, the nodes' metrics add up and every key is on both owners at the same version")
}
