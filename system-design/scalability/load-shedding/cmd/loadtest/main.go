// Command loadtest runs both halves of make load-test:
//
//  1. a deterministic simulation on a virtual clock (internal/sim) that
//     drives the real shedding.Core, Throttle and RetryBudget: every
//     strategy under 1.5x, 2x and 5x overload, the same strategies under
//     bursts, client-side protection, autoscaling, load balancing with
//     readiness and liveness, and shedding per shard. The same numbers are
//     in tests/regression/golden/*.json and checked by a test.
//
//  2. a short real HTTP run: the service on a random loopback port with 4
//     workers, -clients concurrent clients and -requests requests of every
//     route. It prints req/s and latency percentiles (machine dependent) and
//     fails only if an answer was wrong or the counts do not add up.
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

	"tutorials/system-design/scalability/load-shedding/internal/sim"
)

func main() {
	clients := flag.Int("clients", 16, "concurrent clients in the real HTTP run")
	requests := flag.Int("requests", 4000, "requests in the real HTTP run")
	simOnly := flag.Bool("sim-only", false, "skip the real HTTP run")
	httpOnly := flag.Bool("http-only", false, "skip the simulation")
	flag.Parse()

	if !*httpOnly {
		fmt.Println("== 1. deterministic simulation (virtual clock, same numbers every run)")
		fmt.Println("node: 16 workers; mix 10% checkout (critical, 20 ms), 60% browse (10 ms), 10% search (60 ms), 20% prefetch (background, 10 ms):")
		fmt.Println("      mean 16 ms, so capacity is 1,000 req/s. Poisson arrivals for 20 s, measured from 5 s. 4 tenants.")
		fmt.Println("clients: 1 s timeout per attempt (sent as the deadline), 2 retries with 50 ms backoff doubling, +-50% jitter")
		fmt.Println("columns: goodput = requests answered 200 within the timeout per second; success and critical = share of logical requests")
		fmt.Println("(retries included) that succeeded; latency of successful requests from the first try; wasted = worker time spent")
		fmt.Println("on answers nobody waited for; attempts/s = attempts reaching the server; shed = share of those answered 503")
		fmt.Print(sim.Table(sim.RunAll(sim.StrategyComparison())))
		fmt.Println()
		fmt.Println("bursts: 200 ms at 2x then 800 ms at 0.5x (0.8x on average)")
		fmt.Print(sim.Table(sim.RunAll(sim.BurstComparison())))
		fmt.Println()
		fmt.Println("client side, against the max in-flight server")
		fmt.Print(sim.ClientTable(sim.RunAll(sim.ClientComparison())))
		fmt.Println()
		fmt.Println("autoscaling: 800 req/s, then 2,400 req/s from 10 s; a node is added after 5 hot seconds and is ready 30 s later (max 3)")
		for _, r := range sim.RunAll(sim.AutoscaleComparison()) {
			fmt.Printf("%-40s goodput %6.0f req/s over 10-120 s, success %5.1f%%, nodes ready at %v s;", r.Name, r.GoodputRPS, r.SuccessPct, r.ScaleOuts)
			fmt.Printf(" goodput at t=30 s %d, 60 s %d, 100 s %d req/s\n", r.Timeline[30].GoodputRPS, r.Timeline[60].GoodputRPS, r.Timeline[100].GoodputRPS)
		}
		fmt.Println()
		fmt.Println("load balancer: 3 nodes (1,000 + 1,000 + 500 req/s), 2,000 req/s, priority shedding on every node")
		fmt.Print(sim.FleetTable(sim.RunAll(sim.FleetComparison())))
		fmt.Println()
		fmt.Println("per shard: 4 shards x 500 queries/s, 1,200 req/s with half of it for shard 0")
		fmt.Print(sim.PartitionTable(sim.RunPartitions(sim.PartitionComparison())))
		fmt.Println()
	}
	if *simOnly {
		return
	}
	fmt.Printf("== 2. real HTTP run: %d clients, %d requests on 127.0.0.1, server with 4 workers and the full strategy (numbers depend on this machine)\n",
		*clients, *requests)
	res, err := sim.RunHTTP(*clients, *requests)
	if err != nil {
		fmt.Fprintln(os.Stderr, "load test failed:", err)
		os.Exit(1)
	}
	fmt.Printf("%d requests in %.2fs: %.0f req/s; successful requests p50 %.2f ms, p95 %.2f ms, p99 %.2f ms\n",
		res.Requests, res.Elapsed.Seconds(), res.RPS, res.P50Ms, res.P95Ms, res.P99Ms)
	fmt.Printf("attempts %d (200: %d, 503: %d), throttled by the client %d, shed reasons of final answers:",
		res.Attempts, res.ByStatus[200], res.ByStatus[503], res.Throttled)
	for _, k := range sim.SortedKeys(res.ByReason) {
		fmt.Printf(" %s=%d", k, res.ByReason[k])
	}
	fmt.Printf("\nserver: served %.0f, shed %.0f, checkout units reserved %d = ordered %d (%d orders)\n",
		res.Served, res.Shed, res.Reserved, res.Ordered, res.Orders)
	if err := res.Check(); err != nil {
		fmt.Fprintln(os.Stderr, "load test failed:", err)
		os.Exit(1)
	}
	fmt.Println("OK: every attempt got a 200 or a 503 with a reason, and the client's counts equal the server's metrics")
}
