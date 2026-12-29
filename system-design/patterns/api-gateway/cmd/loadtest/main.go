// Command loadtest runs both halves of make load-test:
//
//  1. a deterministic simulation on a virtual clock (internal/sim) that
//     drives the real routing, token checks, rate limiters, cache,
//     breakers, bulkheads and retry budget with a modelled workload (2,400
//     req/s from 2,000 clients plus one abusive client at 600 req/s), and
//     prints three comparisons: 1 vs 4 gateway instances (overhead
//     p50/p95/p99), rate-limit accuracy (local, synced, central) and the
//     isolation of healthy routes while one upstream is slow. The same
//     numbers are in tests/regression/golden/load_test_simulation.json and
//     checked by a regression test.
//
//  2. a short real HTTP run: the services and the gateway on random
//     loopback ports, -clients concurrent clients, -requests requests and
//     route reloads during the run. It prints req/s and latency (machine
//     dependent) and fails only if a request failed or /metrics do not add
//     up.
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

	"tutorials/system-design/patterns/api-gateway/internal/sim"
)

func main() {
	clients := flag.Int("clients", 16, "concurrent clients in the real HTTP run")
	requests := flag.Int("requests", 4000, "requests in the real HTTP run")
	flag.Parse()

	fmt.Println("== 1. deterministic simulation (virtual clock, same numbers every run)")
	fmt.Println("workload: 30 s, 2,400 req/s from 2,000 clients (40% catalog, 25% user, 15% orders, 10% profile fan-out,")
	fmt.Println("5% PUT user, 5% POST orders) + one abusive client at 600 req/s over 64 connections; limit 100 req/s per client;")
	fmt.Println("each instance has 2 cores at 0.5 ms of gateway CPU per request (mean) and sheds above 200 in flight (1,024 when it is alone)")
	fmt.Println()
	fmt.Println("a) scaling the gateway: 1 vs 4 stateless instances behind an L4 balancer")
	fmt.Print(sim.FleetTable(sim.RunAll(sim.Fleet())))
	fmt.Println()
	fmt.Println("b) rate-limit accuracy against the abusive client (4 instances unless stated)")
	fmt.Print(sim.RateLimitTable(sim.RunAll(sim.RateLimits())))
	fmt.Println()
	fmt.Println("c) isolation: orders slows from 15 ms to 800 ms (mean) between 5 s and 20 s; healthy = catalog + users")
	fmt.Print(sim.IsolationTable(sim.RunAll(sim.Isolation())))
	fmt.Println()

	fmt.Printf("== 2. real HTTP run: %d clients, %d requests through the gateway on 127.0.0.1 (numbers depend on this machine)\n", *clients, *requests)
	res, err := sim.RunHTTP(*clients, *requests)
	if err != nil {
		fmt.Fprintln(os.Stderr, "load test failed:", err)
		os.Exit(1)
	}
	fmt.Printf("%d requests in %.2fs: %.0f req/s, p50 %.2f ms, p95 %.2f ms, p99 %.2f ms, errors %d, route reloads during the run %d\n",
		res.Requests, res.Elapsed.Seconds(), res.RPS, res.P50Ms, res.P95Ms, res.P99Ms, res.Errors, res.Reloads)
	routes := make([]string, 0, len(res.ByRoute))
	for r := range res.ByRoute {
		routes = append(routes, r)
	}
	sort.Strings(routes)
	fmt.Print("by route (clients / gateway_requests_total):")
	for _, r := range routes {
		fmt.Printf(" %s=%d/%.0f", r, res.ByRoute[r], res.MetricByRoute[r])
	}
	fmt.Printf("\nupstream connections: %.0f new, %.0f reused from the pool; gateway overhead (worst route, histogram) p50 %.3f ms, p99 %.3f ms\n",
		res.ConnsNew, res.ConnsReused, res.OverheadP50Ms, res.OverheadP99Ms)
	if err := res.Check(); err != nil {
		fmt.Fprintln(os.Stderr, "load test failed:", err)
		os.Exit(1)
	}
	fmt.Println("OK: no errors, and the gateway's /metrics add up to the requests sent")
}
